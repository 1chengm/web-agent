package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.SharedUserMemoryStore;
import com.mcc.webagent.agent.builder.BuilderCircuitBreakerMiddleware;
import com.mcc.webagent.agent.config.ModelFactory;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.tool.WebFetchAgentTool;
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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 基于 AgentScope {@link HarnessAgent} 的模式处理器抽象基类，
 * 统一托管跨模式共享用户记忆（{@link SharedUserMemoryStore}）、分布式状态存储与生命周期销毁。
 *
 * @author mcc
 * @since 2026-11-24
 */
public abstract class AbstractHarnessModeHandler implements AgentModeHandler {

    protected static final long CANCEL_FALLBACK_DELAY_MS = 1500L;

    private final WebAgentProperties properties;
    private final ModelFactory modelFactory;
    private final DistributedStore distributedStore;
    private final SharedUserMemoryStore sharedUserMemoryStore;

    private volatile HarnessAgent cachedAgent;

    protected AbstractHarnessModeHandler(
            WebAgentProperties properties,
            ModelFactory modelFactory,
            DistributedStore distributedStore,
            SharedUserMemoryStore sharedUserMemoryStore) {
        this.properties = properties;
        this.modelFactory = modelFactory;
        this.distributedStore = distributedStore;
        this.sharedUserMemoryStore = sharedUserMemoryStore;
    }

    /**
     * 返回当前模式的系统提示词。
     *
     * @return 系统提示词
     */
    protected abstract String systemPrompt();

    /**
     * 返回最大推理迭代轮数。
     *
     * @return 最大迭代次数
     */
    protected abstract int maxIters();

    /**
     * 可选自定义工具集（纯对话模式返回 {@code null}）。
     *
     * @return 自定义 Toolkit，可为 null
     */
    protected Toolkit customToolkit() {
        return null;
    }

    /**
     * 解析当前模式实际生效的主模型槽位：优先使用 {@link #primaryModelSlot()}，未配置时回退 {@link ModelSlotEnum#CHAT}。
     */
    protected ModelSlotEnum resolveEffectiveModelSlot() {
        ModelSlotEnum preferred = primaryModelSlot() != null ? primaryModelSlot() : ModelSlotEnum.CHAT;
        return modelFactory.hasSlot(preferred) ? preferred : ModelSlotEnum.CHAT;
    }

    /**
     * 统一执行单轮 {@link HarnessAgent} 流式推理、运行时上下文注入与停止中断句柄注册模板方法。
     */
    protected void executeHarnessRun(
            TurnExecutionContext ctx,
            String effectiveUserInput,
            Consumer<RuntimeContext> contextCustomizer,
            Runnable extraInterruptHook,
            Consumer<TurnExecutionHandle> onHandleReady) {

        HarnessAgent agent = getOrCreateAgent();
        RuntimeContext runtimeContext = RuntimeContext.builder()
                .userId(String.valueOf(ctx.userId()))
                .sessionId(ctx.sessionId())
                .build();
        runtimeContext.put(AgentEventMapper.class, ctx.eventMapper());
        runtimeContext.put(
                TurnModelOptions.class,
                new TurnModelOptions(ctx.enableThinking(), ctx.enableWebSearch()));
        if (contextCustomizer != null) {
            contextCustomizer.accept(runtimeContext);
        }

        String text = (effectiveUserInput != null && !effectiveUserInput.isBlank())
                ? effectiveUserInput
                : ctx.userContent();
        Msg inputMsg = Msg.builder()
                .role(MsgRole.USER)
                .textContent(text)
                .build();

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

        ModelSlotEnum usageSlot = resolveEffectiveModelSlot();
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
     * 懒加载并缓存当前模式的单例 {@link HarnessAgent}（多租户按 slot 隔离线程安全）。
     *
     * @return HarnessAgent 实例
     */
    protected HarnessAgent getOrCreateAgent() {
        HarnessAgent existing = cachedAgent;
        if (existing != null) {
            return existing;
        }
        synchronized (this) {
            if (cachedAgent != null) {
                return cachedAgent;
            }
            if (distributedStore == null || sharedUserMemoryStore == null) {
                throw new IllegalStateException("DistributedStore 或 SharedUserMemoryStore 不可用");
            }
            Path workspaceDir = Path.of(System.getProperty("java.io.tmpdir"), "web-agent-workspaces", agentId());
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
                    .agentId(agentId())
                    .name(agentId())
                    .workspace(workspaceDir)
                    .model(modelFactory.getModel(resolveEffectiveModelSlot()))
                    .sysPrompt(systemPrompt())
                    .distributedStore(distributedStore)
                    .filesystem(new RemoteFilesystemSpec(sharedUserMemoryStore).isolationScope(IsolationScope.USER))
                    .memory(memoryConfig)
                    .maxIters(maxIters())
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
                    // web_app 模式的 built_and_preview_site 会同步等待整个沙箱构建，
                    // 默认 PT5M 会把仍在正常执行的构建判为超时，这里放宽到可配置值。
                    .toolExecutionConfig(ExecutionConfig.builder()
                            .timeout(Duration.ofSeconds(properties.getSandbox().getBuildToolTimeoutSeconds()))
                            .build())
                    .middleware(new TurnOptionsMiddleware())
                    .middleware(new BuilderCircuitBreakerMiddleware(EventSourceEnum.MAIN, false));

            Toolkit toolkit = customToolkit();
            if (toolkit == null) {
                toolkit = new Toolkit();
            }
            toolkit.registerAgentTool(new WebFetchAgentTool());
            builder.toolkit(toolkit);
            if (!properties.getMemory().isCompactionEnabled()) {
                builder.disableCompaction();
            }

            cachedAgent = builder.build();
            return cachedAgent;
        }
    }

    @Override
    public void evictStateCache(Long userId, String sessionId) {
        HarnessAgent agent = cachedAgent;
        if (agent != null && userId != null && sessionId != null && !sessionId.isBlank()) {
            agent.clearStateCache(String.valueOf(userId), sessionId);
        }
    }

    /**
     * 容器关闭时优雅释放 {@link HarnessAgent} 资源。
     */
    @PreDestroy
    public void shutdown() {
        HarnessAgent agent = cachedAgent;
        if (agent != null) {
            try {
                agent.close();
            } catch (Exception ignored) {
                // 停机阶段忽略关闭异常
            }
        }
    }
}
