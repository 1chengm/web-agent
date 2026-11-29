package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.context.TurnExecutionHandle;
import com.mcc.webagent.agent.context.TurnModelOptions;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.memory.SharedUserMemoryStore;
import com.mcc.webagent.agent.middleware.BuilderCircuitBreakerMiddleware;
import com.mcc.webagent.agent.middleware.TurnOptionsMiddleware;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.agent.tool.WebFetchAgentTool;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.core.agent.AgentRun;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.DistributedStore;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.spec.RemoteFilesystemSpec;
import io.agentscope.harness.agent.memory.MemoryConfig;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 基于组合模式的 AgentScope {@link HarnessAgent} 统一运行执行器：
 * 集中托管各模式的 {@link HarnessAgent} 单例缓存、跨模式共享用户长期记忆（{@link SharedUserMemoryStore}）、
 * 轮次中间件、流式执行、协作式中断以及容器停机销毁，彻底取代模板继承基类。
 *
 * @author mcc
 * @since 2026-11-29
 */
@Component
@RequiredArgsConstructor
public class HarnessAgentExecutor {

    public static final long CANCEL_FALLBACK_DELAY_MS = 1500L;

    private final WebAgentProperties properties;
    private final ModelFactory modelFactory;
    private final ObjectProvider<DistributedStore> distributedStoreProvider;
    private final ObjectProvider<SharedUserMemoryStore> sharedUserMemoryStoreProvider;

    private final Map<AgentModeEnum, HarnessAgent> cachedAgents = new ConcurrentHashMap<>(4);

    /**
     * 执行单轮 {@link HarnessAgent} 流式推理、运行时上下文注入与停止中断句柄注册。
     */
    public void execute(
            TurnExecutionContext ctx,
            HarnessRunSpec spec,
            Consumer<TurnExecutionHandle> onHandleReady) {

        HarnessAgent agent = getOrCreateAgent(spec);
        RuntimeContext runtimeContext = RuntimeContext.builder()
                .userId(String.valueOf(ctx.userId()))
                .sessionId(ctx.sessionId())
                .build();
        runtimeContext.put(AgentEventMapper.class, ctx.eventMapper());
        runtimeContext.put(
                TurnModelOptions.class,
                new TurnModelOptions(ctx.enableThinking(), ctx.enableWebSearch()));
        if (spec.contextCustomizer() != null) {
            spec.contextCustomizer().accept(runtimeContext);
        }

        String text = (spec.effectiveUserInput() != null && !spec.effectiveUserInput().isBlank())
                ? spec.effectiveUserInput()
                : ctx.userContent();
        Msg inputMsg = Msg.builder()
                .role(MsgRole.USER)
                .textContent(text)
                .build();

        AgentRun<AgentEvent> run = agent.prepareRun(List.of(inputMsg), runtimeContext);
        if (onHandleReady != null) {
            onHandleReady.accept(() -> {
                ctx.stopRequested().set(true);
                if (spec.extraInterruptHook() != null) {
                    spec.extraInterruptHook().run();
                }
                run.interrupt();
                agent.interrupt(runtimeContext);
                CompletableFuture.delayedExecutor(CANCEL_FALLBACK_DELAY_MS, TimeUnit.MILLISECONDS)
                        .execute(run::cancel);
            });
        }

        ModelSlotEnum usageSlot = resolveEffectiveModelSlot(spec.primaryModelSlot());
        run.stream()
                .doOnNext(event -> {
                    if (ctx.stopRequested().get()) {
                        run.interrupt();
                        return;
                    }
                    ctx.eventMapper().handleAgentEvent(event, EventSourceEnum.MAIN, usageSlot);
                })
                .blockLast();
    }

    /**
     * 驱逐指定模式下某用户会话在 JVM 内存中的 AgentScope 状态缓存。
     */
    public void evictStateCache(AgentModeEnum mode, Long userId, String sessionId) {
        HarnessAgent agent = mode != null ? cachedAgents.get(mode) : null;
        if (agent != null && userId != null && sessionId != null && !sessionId.isBlank()) {
            agent.clearStateCache(String.valueOf(userId), sessionId);
        }
    }

    /**
     * 解析实际生效的主模型槽位：优先使用模式首选槽位，未配置时回退 {@link ModelSlotEnum#CHAT}。
     */
    public ModelSlotEnum resolveEffectiveModelSlot(ModelSlotEnum preferredSlot) {
        ModelSlotEnum preferred = preferredSlot != null ? preferredSlot : ModelSlotEnum.CHAT;
        return modelFactory.hasSlot(preferred) ? preferred : ModelSlotEnum.CHAT;
    }

    private HarnessAgent getOrCreateAgent(HarnessRunSpec spec) {
        return cachedAgents.computeIfAbsent(spec.mode(), ignored -> buildAgent(spec));
    }

    private HarnessAgent buildAgent(HarnessRunSpec spec) {
        DistributedStore distributedStore = distributedStoreProvider != null
                ? distributedStoreProvider.getIfAvailable()
                : null;
        SharedUserMemoryStore sharedUserMemoryStore = sharedUserMemoryStoreProvider != null
                ? sharedUserMemoryStoreProvider.getIfAvailable()
                : null;
        if (distributedStore == null || sharedUserMemoryStore == null) {
            throw new IllegalStateException("DistributedStore 或 SharedUserMemoryStore 不可用");
        }

        String agentId = spec.agentId();
        Path workspaceDir = Path.of(System.getProperty("java.io.tmpdir"), "web-agent-workspaces", agentId);
        try {
            Files.createDirectories(workspaceDir);
        } catch (IOException e) {
            throw new IllegalStateException("创建 Agent 工作目录失败", e);
        }

        MemoryConfig memoryConfig = MemoryConfig.builder()
                .model(modelFactory.hasSlot(ModelSlotEnum.MEMORY)
                        ? modelFactory.getModel(ModelSlotEnum.MEMORY)
                        : modelFactory.getModel(ModelSlotEnum.CHAT))
                .flushTrigger(properties.getMemory().isFlushEnabled()
                        ? MemoryConfig.FlushTrigger.always()
                        : MemoryConfig.FlushTrigger.never())
                .build();

        HarnessAgent.Builder builder = HarnessAgent.builder()
                .agentId(agentId)
                .name(agentId)
                .workspace(workspaceDir)
                .model(modelFactory.getModel(resolveEffectiveModelSlot(spec.primaryModelSlot())))
                .sysPrompt(spec.systemPrompt())
                .distributedStore(distributedStore)
                .filesystem(new RemoteFilesystemSpec(sharedUserMemoryStore).isolationScope(IsolationScope.USER))
                .memory(memoryConfig)
                .maxIters(spec.maxIters())
                .checkRunning(false)
                .disableShellTool()
                .disableWebTools()
                .disableFilesystemTools()
                .disableSubagents()
                .disableDynamicSubagents()
                .disableDynamicSkills()
                .disableDefaultWorkspaceSkills()
                .permissionContext(PermissionContextState.builder()
                        .mode(PermissionMode.BYPASS)
                        .build())
                // web_app 模式的 build_and_preview_site 会同步等待整个沙箱构建，
                // 默认 PT5M 会把仍在正常执行的构建判为超时，这里放宽到可配置值。
                .toolExecutionConfig(ExecutionConfig.builder()
                        .timeout(Duration.ofSeconds(properties.getSandbox().getBuildToolTimeoutSeconds()))
                        .build())
                .middleware(new TurnOptionsMiddleware())
                .middleware(new BuilderCircuitBreakerMiddleware(EventSourceEnum.MAIN, false));

        Toolkit toolkit = spec.toolkitSupplier() != null ? spec.toolkitSupplier().get() : null;
        if (toolkit == null) {
            toolkit = new Toolkit();
        }
        toolkit.registerAgentTool(new WebFetchAgentTool());
        builder.toolkit(toolkit);
        if (!properties.getMemory().isCompactionEnabled()) {
            builder.disableCompaction();
        }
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
