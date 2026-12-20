package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.context.TurnExecutionHandle;
import com.mcc.webagent.agent.context.TurnModelOptions;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.memory.SharedUserMemoryStore;
import com.mcc.webagent.agent.middleware.ToolArgsCaptureMiddleware;
import com.mcc.webagent.agent.middleware.TurnOptionsMiddleware;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.agent.tool.WebFetchAgentTool;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ArtifactManager;
import io.agentscope.core.agent.AgentRun;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Base64Source;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.ImageBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.DistributedStore;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.filesystem.RoutedSandboxFilesystem;
import io.agentscope.harness.agent.filesystem.remote.RemoteFilesystem;
import io.agentscope.harness.agent.filesystem.sandbox.SandboxBackedFilesystem;
import io.agentscope.harness.agent.filesystem.spec.RemoteFilesystemSpec;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 基于组合模式的 AgentScope {@link HarnessAgent} 统一运行执行器：
 * 集中托管各模式缓存实例（按 {@link AgentMemoryPolicy} 隔离记忆策略）、公共 {@link HarnessAgent.Builder} 基座、
 * 跨模式共享用户长期记忆（{@link SharedUserMemoryStore}）、轮次中间件、流式执行、协作式中断以及容器停机销毁。
 *
 * @author mcc
 * @since 2026-11-29
 */
@Component
@RequiredArgsConstructor
public class HarnessAgentExecutor {

    public static final long CANCEL_FALLBACK_DELAY_MS = 1500L;

    private static final String WORKSPACE_ROOT_DIR = "web-agent-workspaces";
    private static final String NO_MEMORY_WORKSPACE_SUFFIX = "-nomem";

    private final WebAgentProperties properties;
    private final ModelFactory modelFactory;
    private final DistributedStore distributedStore;
    private final SharedUserMemoryStore sharedUserMemoryStore;
    private final ArtifactManager artifactManager;

    private final Map<AgentCacheKey, HarnessAgent> cachedAgents = new ConcurrentHashMap<>(8);

    /**
     * Agent 实例缓存复合键：由 {@link HarnessRunSpec} 自身声明的 {@code (mode, profileKey)} 与 {@link AgentMemoryPolicy} 共同隔离，
     * 执行器底层不感知上层渠道业务细节。
     */
    public record AgentCacheKey(AgentModeEnum mode, String profileKey, AgentMemoryPolicy memoryPolicy) {

        public static AgentCacheKey from(HarnessRunSpec spec, AgentMemoryPolicy memoryPolicy) {
            return new AgentCacheKey(spec.mode(), spec.profileKey(), memoryPolicy);
        }
    }

    /**
     * 使用缓存的 {@link HarnessAgent} 实例执行单轮流式推理。
     */
    public void execute(
            TurnExecutionContext ctx,
            HarnessRunSpec spec,
            Consumer<TurnExecutionHandle> onHandleReady) {
        AgentMemoryPolicy memoryPolicy = AgentMemoryPolicy.fromContext(ctx);
        AgentCacheKey cacheKey = AgentCacheKey.from(spec, memoryPolicy);
        HarnessAgent agent = cachedAgents.computeIfAbsent(cacheKey, key -> buildAgent(spec, key.memoryPolicy()));
        executeWithAgent(agent, ctx, spec, onHandleReady);
    }

    /**
     * 对任意 {@link HarnessAgent}（缓存实例或单轮短生命周期实例）执行统一流式推理、上下文注入与协作中断，
     * 直接复用 {@link HarnessRunSpec}，零重复 Param 包装类。
     */
    public void executeWithAgent(
            HarnessAgent agent,
            TurnExecutionContext ctx,
            HarnessRunSpec spec,
            Consumer<TurnExecutionHandle> onHandleReady) {

        String effectiveInput = (spec.effectiveUserInput() != null && !spec.effectiveUserInput().isBlank())
                ? spec.effectiveUserInput()
                : ctx.buildPrefixedUserContent();
        ModelSlotEnum usageSlot = modelFactory.resolve(spec.primaryModelSlot()).getSlot();
        Consumer<RuntimeContext> contextCustomizer = spec.contextCustomizer();
        Runnable extraInterruptHook = spec.extraInterruptHook();

        RuntimeContext runtimeContext = RuntimeContext.builder()
                .userId(ctx.resolveAgentUserKey())
                .sessionId(ctx.sessionId())
                .build();
        runtimeContext.put(AgentEventMapper.class, ctx.eventMapper());
        runtimeContext.put(
                TurnModelOptions.class,
                new TurnModelOptions(ctx.enableThinking(), ctx.enableWebSearch()));
        if (contextCustomizer != null) {
            contextCustomizer.accept(runtimeContext);
        }

        List<ArtifactManager.StagedUploadFile> turnImages = (artifactManager != null)
                ? artifactManager.listTurnImageFiles(ctx.userId(), ctx.attachmentIds())
                : List.of();
        Msg inputMsg;
        if (turnImages.isEmpty()) {
            inputMsg = Msg.builder()
                    .role(MsgRole.USER)
                    .textContent(effectiveInput)
                    .build();
        } else {
            List<ContentBlock> blocks = new ArrayList<>(1 + turnImages.size());
            blocks.add(TextBlock.builder().text(effectiveInput).build());
            for (ArtifactManager.StagedUploadFile img : turnImages) {
                blocks.add(ImageBlock.builder()
                        .source(Base64Source.builder()
                                .mediaType(img.contentType())
                                .data(Base64.getEncoder().encodeToString(img.bytes()))
                                .build())
                        .build());
            }
            inputMsg = Msg.builder()
                    .role(MsgRole.USER)
                    .content(blocks)
                    .build();
        }

        AgentRun<AgentEvent> run = agent.prepareRun(List.of(inputMsg), runtimeContext);
        if (onHandleReady != null) {
            onHandleReady.accept(() -> {
                ctx.stopRequested().set(true);
                if (extraInterruptHook != null) {
                    extraInterruptHook.run();
                }
                run.interrupt();
                agent.interrupt(runtimeContext);
                CompletableFuture.delayedExecutor(CANCEL_FALLBACK_DELAY_MS, TimeUnit.MILLISECONDS)
                        .execute(run::cancel);
            });
        }

        run.stream()
                .doOnNext(event -> {
                    if (ctx.stopRequested().get()) {
                        if (extraInterruptHook != null) {
                            extraInterruptHook.run();
                        }
                        run.interrupt();
                        return;
                    }
                    ctx.eventMapper().handleAgentEvent(event, EventSourceEnum.MAIN, usageSlot);
                })
                .blockLast();
    }

    /**
     * 构造统一配置的 {@link HarnessAgent.Builder} 基座（含模型槽位、公共中间件、超时、权限与 {@link AgentMemoryPolicy}），
     * 供缓存模式与单轮沙箱模式共享，消除重复拼装。
     */
    public HarnessAgent.Builder createBaseBuilder(
            HarnessRunSpec spec, Path workspaceDir, AgentMemoryPolicy memoryPolicy) {
        String agentId = spec.agentId();
        HarnessAgent.Builder builder = HarnessAgent.builder()
                .agentId(agentId)
                .name(agentId)
                .workspace(workspaceDir)
                .model(modelFactory.resolve(spec.primaryModelSlot()).getModel())
                .sysPrompt(spec.systemPrompt())
                .distributedStore(distributedStore)
                .maxIters(spec.maxIters())
                .checkRunning(false)
                .disableWebTools()
                .disableFilesystemTools()
                .disableSubagents()
                .disableDynamicSubagents()
                .disableDefaultWorkspaceSkills()
                .permissionContext(PermissionContextState.builder()
                        .mode(PermissionMode.BYPASS)
                        .build())
                .toolExecutionConfig(ExecutionConfig.builder()
                        .timeout(Duration.ofSeconds(properties.getSandbox().getToolTimeoutSeconds()))
                        .build())
                .middleware(new TurnOptionsMiddleware())
                .middleware(new ToolArgsCaptureMiddleware(EventSourceEnum.MAIN));
        memoryPolicy.apply(builder, modelFactory, properties.getMemory());
        return builder;
    }

    /**
     * 驱逐指定模式下某用户会话在 JVM 内存中的 AgentScope 状态缓存。
     */
    public void evictStateCache(AgentModeEnum mode, Long userId, String sessionId) {
        if (userId != null) {
            evictStateCache(mode, String.valueOf(userId), sessionId);
        }
    }

    /**
     * 按隔离键 {@code agentUserKey} 同时驱逐指定模式各记忆策略缓存位中的状态缓存。
     */
    public void evictStateCache(AgentModeEnum mode, String agentUserKey, String sessionId) {
        if (mode == null
                || agentUserKey == null
                || agentUserKey.isBlank()
                || sessionId == null
                || sessionId.isBlank()) {
            return;
        }
        for (Map.Entry<AgentCacheKey, HarnessAgent> entry : cachedAgents.entrySet()) {
            if (entry.getKey().mode() == mode && entry.getValue() != null) {
                entry.getValue().clearStateCache(agentUserKey, sessionId);
            }
        }
    }

    /**
     * 为沙箱文件系统统一挂载跨模式共享长期记忆路由（{@code MEMORY.md} / {@code memory/}），
     * 禁用记忆时直接返回原沙箱文件系统，命名空间与 {@link RemoteFilesystemSpec} 严格对齐。
     */
    public AbstractFilesystem wrapSandboxWithMemoryRoutes(
            SandboxBackedFilesystem sandboxFs, String agentId, AgentMemoryPolicy memoryPolicy) {
        if (!memoryPolicy.isEnabled()) {
            return sandboxFs;
        }
        RemoteFilesystem rootMemoryFs = new RemoteFilesystem(
                sharedUserMemoryStore,
                rc -> List.of("agents", agentId, "users", resolveUserSegment(rc), "root"));
        RemoteFilesystem dailyMemoryFs = new RemoteFilesystem(
                sharedUserMemoryStore,
                rc -> List.of("agents", agentId, "users", resolveUserSegment(rc), "memory"));
        Map<String, AbstractFilesystem> routes = new LinkedHashMap<>(4);
        routes.put("MEMORY.md", rootMemoryFs);
        routes.put("memory/", dailyMemoryFs);
        return new RoutedSandboxFilesystem(sandboxFs, routes);
    }

    public DistributedStore distributedStore() {
        return distributedStore;
    }

    private static String resolveUserSegment(RuntimeContext rc) {
        String uid = rc != null ? rc.getUserId() : null;
        return (uid != null && !uid.isBlank()) ? uid.trim() : "anonymous";
    }

    HarnessAgent buildAgent(HarnessRunSpec spec, AgentMemoryPolicy memoryPolicy) {
        String agentId = spec.agentId();
        String workspaceDirName = memoryPolicy.isEnabled() ? agentId : agentId + NO_MEMORY_WORKSPACE_SUFFIX;
        Path workspaceDir = Path.of(System.getProperty("java.io.tmpdir"), WORKSPACE_ROOT_DIR, workspaceDirName);
        try {
            Files.createDirectories(workspaceDir);
        } catch (IOException e) {
            throw new IllegalStateException("创建 Agent 工作目录失败", e);
        }

        HarnessAgent.Builder builder = createBaseBuilder(spec, workspaceDir, memoryPolicy)
                .disableShellTool()
                .disableDynamicSkills();
        if (memoryPolicy.isEnabled()) {
            builder.filesystem(new RemoteFilesystemSpec(sharedUserMemoryStore).isolationScope(IsolationScope.USER));
        }

        Toolkit toolkit = spec.toolkitSupplier() != null ? spec.toolkitSupplier().get() : null;
        if (toolkit == null) {
            toolkit = new Toolkit();
        }
        toolkit.registerAgentTool(new WebFetchAgentTool());
        builder.toolkit(toolkit);
        return builder.build();
    }

    /**
     * 容器关闭时优雅释放所有已缓存的 {@link HarnessAgent} 资源。
     */
    @PreDestroy
    public void shutdown() {
        for (HarnessAgent agent : cachedAgents.values()) {
            try {
                agent.close();
            } catch (Exception ignored) {
                // 停机阶段忽略关闭异常
            }
        }
        cachedAgents.clear();
    }
}
