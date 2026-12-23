package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.context.TurnExecutionHandle;
import com.mcc.webagent.agent.context.TurnModelOptions;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.memory.SharedUserMemoryStore;
import com.mcc.webagent.agent.middleware.ModelRoutingMiddleware;
import com.mcc.webagent.agent.middleware.RequestContextMiddleware;
import com.mcc.webagent.agent.middleware.ToolArgsCaptureMiddleware;
import com.mcc.webagent.agent.middleware.TurnOptionsMiddleware;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.agent.model.NonThinkingModelDecorator;
import com.mcc.webagent.agent.tool.WebFetchAgentTool;
import com.mcc.webagent.common.constant.AgentPromptConstant;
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
import io.agentscope.core.model.Model;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.DistributedStore;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.remote.RemoteFilesystem;
import io.agentscope.harness.agent.filesystem.spec.RemoteFilesystemSpec;
import io.agentscope.harness.agent.memory.MemoryConfig;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 基于组合模式的 AgentScope {@link HarnessAgent} 统一运行执行器：
 * 集中托管全部模式（{@code chat} / {@code ppt} / {@code task}）的实例缓存、公共 {@link HarnessAgent.Builder} 基座、
 * 跨模式共享用户长期记忆（{@link SharedUserMemoryStore}）、流式执行、协作式中断以及停机销毁。
 *
 * @author mcc
 * @since 2026-11-29
 */
@Component
@RequiredArgsConstructor
public class HarnessAgentExecutor {

    public static final long CANCEL_FALLBACK_DELAY_MS = 1500L;
    static final double COMPACTION_TRIGGER_RATIO = 0.70d;
    static final int COMPACTION_KEEP_MESSAGES = 24;
    static final Duration CHAT_MEMORY_FLUSH_MIN_GAP = Duration.ofMinutes(30);

    private static final String WORKSPACE_ROOT_DIR = "web-agent-workspaces";

    private final WebAgentProperties properties;
    private final ModelFactory modelFactory;
    private final DistributedStore distributedStore;
    private final SharedUserMemoryStore sharedUserMemoryStore;
    private final ArtifactManager artifactManager;
    private final WebFetchAgentTool webFetchAgentTool;

    private final Map<AgentCacheKey, HarnessAgent> cachedAgents = new ConcurrentHashMap<>(8);

    /**
     * Agent 实例缓存复合键：由 {@link HarnessRunSpec} 自身声明的 {@code (mode, profileKey)} 隔离。
     */
    public record AgentCacheKey(AgentModeEnum mode, String profileKey) {

        public static AgentCacheKey from(HarnessRunSpec spec) {
            return new AgentCacheKey(spec.mode(), spec.profileKey());
        }
    }

    /**
     * 统一执行入口：按 {@code (mode, profileKey)} 复用缓存的 {@link HarnessAgent} 实例执行单轮流式推理。
     */
    public void execute(
            TurnExecutionContext ctx,
            HarnessRunSpec spec,
            Consumer<TurnExecutionHandle> onHandleReady) {
        HarnessAgent agent = cachedAgents.computeIfAbsent(AgentCacheKey.from(spec), key -> buildAgent(spec));
        executeWithAgent(agent, ctx, spec, onHandleReady);
    }

    /**
     * 对指定 {@link HarnessAgent} 执行统一流式推理、上下文注入与协作中断。
     */
    public void executeWithAgent(
            HarnessAgent agent,
            TurnExecutionContext ctx,
            HarnessRunSpec spec,
            Consumer<TurnExecutionHandle> onHandleReady) {

        String effectiveInput = (spec.effectiveUserInput() != null && !spec.effectiveUserInput().isBlank())
                ? spec.effectiveUserInput()
                : ctx.buildPrefixedUserContent();
        Consumer<RuntimeContext> contextCustomizer = spec.contextCustomizer();
        Runnable extraInterruptHook = spec.extraInterruptHook();

        RuntimeContext runtimeContext = RuntimeContext.builder()
                .userId(ctx.resolveAgentUserKey())
                .sessionId(ctx.sessionId())
                .build();
        runtimeContext.put(TurnExecutionContext.class, ctx);
        runtimeContext.put(AgentEventMapper.class, ctx.eventMapper());
        ModelFactory.ResolvedModel resolved = ctx.resolvedModel();
        if (resolved != null) {
            runtimeContext.put(ModelFactory.ResolvedModel.class, resolved);
            runtimeContext.put(
                    TurnModelOptions.class,
                    new TurnModelOptions(
                            ctx.enableThinking(),
                            ctx.enableWebSearch(),
                            resolved.getProtocol(),
                            resolved.isPlatformManaged(),
                            resolved.isSupportsThinking()));
        } else {
            runtimeContext.put(
                    TurnModelOptions.class,
                    new TurnModelOptions(ctx.enableThinking(), ctx.enableWebSearch()));
        }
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
                    ctx.eventMapper().handleAgentEvent(event, EventSourceEnum.MAIN);
                })
                .blockLast();
    }

    /**
     * 按隔离键 {@code agentUserKey} 同时驱逐指定模式各缓存位中的状态缓存。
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
     * 为原生沙箱 {@link HarnessAgent.Builder} 挂载跨模式共享长期记忆路由（{@code MEMORY.md} / {@code memory/}），
     * 命名空间与 {@link RemoteFilesystemSpec} 严格对齐。
     */
    public void applyMemoryRoutes(HarnessAgent.Builder builder, String agentId) {
        builder.filesystemRoute("MEMORY.md", new RemoteFilesystem(
                sharedUserMemoryStore,
                rc -> List.of("agents", agentId, "users", resolveUserSegment(rc), "root")));
        builder.filesystemRoute("memory/", new RemoteFilesystem(
                sharedUserMemoryStore,
                rc -> List.of("agents", agentId, "users", resolveUserSegment(rc), "memory")));
    }

    HarnessAgent buildAgent(HarnessRunSpec spec) {
        Path workspaceDir = resolveWorkspaceDir(spec.agentId());
        HarnessAgent.Builder builder = createBaseBuilder(spec, workspaceDir, !spec.disableLongTermMemory());

        if (spec.builderCustomizer() != null) {
            spec.builderCustomizer().accept(builder);
            Toolkit customToolkit = spec.toolkitSupplier() != null ? spec.toolkitSupplier().get() : null;
            if (customToolkit != null) {
                builder.toolkit(customToolkit);
            }
            return builder.build();
        }

        builder.disableFilesystemTools()
                .disableShellTool()
                .disableDynamicSkills()
                .filesystem(new RemoteFilesystemSpec(sharedUserMemoryStore).isolationScope(IsolationScope.USER));

        Toolkit toolkit = spec.toolkitSupplier() != null ? spec.toolkitSupplier().get() : null;
        if (toolkit == null) {
            toolkit = new Toolkit();
        }
        if (webFetchAgentTool != null) {
            toolkit.registerAgentTool(webFetchAgentTool);
        }
        builder.toolkit(toolkit);
        return builder.build();
    }

    private HarnessAgent.Builder createBaseBuilder(
            HarnessRunSpec spec, Path workspaceDir, boolean enableLongTermMemory) {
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
                .disableSubagents()
                .disableDynamicSubagents()
                .disableDefaultWorkspaceSkills()
                .permissionContext(PermissionContextState.builder()
                        .mode(PermissionMode.BYPASS)
                        .build())
                .toolExecutionConfig(ExecutionConfig.builder()
                        .timeout(Duration.ofSeconds(properties.getSandbox().getToolTimeoutSeconds()))
                        .build())
                .middleware(new ModelRoutingMiddleware())
                .middleware(new TurnOptionsMiddleware())
                .middleware(new RequestContextMiddleware())
                .middleware(new ToolArgsCaptureMiddleware(EventSourceEnum.MAIN))
                .compaction(buildCompactionConfig(spec, enableLongTermMemory));
        if (enableLongTermMemory) {
            builder.memory(buildMemoryConfig(spec));
        } else {
            builder.disableMemoryHooks()
                    .disableMemoryTools()
                    .disableWorkspaceContext()
                    .disableTranscript();
        }
        return builder;
    }

    CompactionConfig buildCompactionConfig(HarnessRunSpec spec, boolean enableLongTermMemory) {
        int primaryWindow = resolvePrimaryContextWindow(spec);
        int triggerTokens = Math.max(1, (int) Math.round(primaryWindow * COMPACTION_TRIGGER_RATIO));
        return CompactionConfig.builder()
                .triggerMessages(0)
                .triggerTokens(triggerTokens)
                .keepMessages(COMPACTION_KEEP_MESSAGES)
                .flushBeforeCompact(enableLongTermMemory && spec.mode() == AgentModeEnum.CHAT)
                .model(resolveCompactModel(spec))
                .build();
    }

    private int resolvePrimaryContextWindow(HarnessRunSpec spec) {
        if (spec == null || modelFactory == null) {
            return ModelFactory.DEFAULT_CONTEXT_WINDOW;
        }
        ModelFactory.ResolvedModel resolved = modelFactory.resolveOptional(spec.primaryModelSlot())
                .orElseGet(() -> modelFactory.resolve(spec.primaryModelSlot()));
        if (resolved != null && resolved.getContextWindow() > 0) {
            return resolved.getContextWindow();
        }
        return ModelFactory.DEFAULT_CONTEXT_WINDOW;
    }

    MemoryConfig buildMemoryConfig(HarnessRunSpec spec) {
        Model memoryModel = new NonThinkingModelDecorator(modelFactory.resolve(ModelSlotEnum.MEMORY).getModel());
        MemoryConfig.FlushTrigger flushTrigger = spec.mode() == AgentModeEnum.CHAT
                ? MemoryConfig.FlushTrigger.throttled(CHAT_MEMORY_FLUSH_MIN_GAP)
                : MemoryConfig.FlushTrigger.never();
        return MemoryConfig.builder()
                .model(memoryModel)
                .flushPrompt(AgentPromptConstant.MEMORY_FLUSH_PROMPT)
                .flushTrigger(flushTrigger)
                .build();
    }

    private Model resolveCompactModel(HarnessRunSpec spec) {
        Model base = modelFactory.resolveFirstAvailable(
                        ModelSlotEnum.COMPACT.getCode(),
                        ModelSlotEnum.MEMORY.getCode(),
                        ModelSlotEnum.CHAT.getCode())
                .map(ModelFactory.ResolvedModel::getModel)
                .orElseGet(() -> modelFactory.resolve(spec.primaryModelSlot()).getModel());
        return new NonThinkingModelDecorator(base);
    }

    private static Path resolveWorkspaceDir(String agentId) {
        Path workspaceDir = Path.of(System.getProperty("java.io.tmpdir"), WORKSPACE_ROOT_DIR, agentId);
        try {
            Files.createDirectories(workspaceDir);
            return workspaceDir;
        } catch (IOException e) {
            throw new IllegalStateException("创建 Agent 工作目录失败", e);
        }
    }

    private static String resolveUserSegment(RuntimeContext rc) {
        String uid = rc != null ? rc.getUserId() : null;
        return (uid != null && !uid.isBlank()) ? uid.trim() : "anonymous";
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
