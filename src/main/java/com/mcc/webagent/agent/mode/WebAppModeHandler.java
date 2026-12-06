package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnBuildContext;
import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.context.TurnExecutionHandle;
import com.mcc.webagent.agent.tool.BuildAndPreviewSiteTool;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.service.VisualSelectionService;
import io.agentscope.core.agent.AgentRun;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.tool.Toolkit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 构建应用模式（{@code web_app}）策略处理器：支持纯文本需求讨论与共享记忆，
 * 当用户明确要求生成/修改应用（或在画布中点选元素做定向修改）时，通过受控工具 {@link BuildAndPreviewSiteTool}
 * 委派至隔离的 Runtime B 并透传安全提取的 {@code <selected_elements>} 双层源码上下文。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
@RequiredArgsConstructor
public class WebAppModeHandler implements AgentModeHandler {

    private static final int WEB_APP_MAX_ITERS = 10;

    private final HarnessAgentExecutor harnessExecutor;
    private final BuildAndPreviewSiteTool buildAndPreviewSiteTool;
    private final VisualSelectionService visualSelectionService;

    @Override
    public AgentModeEnum mode() {
        return AgentModeEnum.WEB_APP;
    }

    /**
     * 拼装包含可选 {@code <selected_elements>} 上下文的主 Agent 当轮输入（不污染已落盘的用户消息文本）。
     */
    public String buildEffectiveUserPrompt(TurnExecutionContext ctx, String selectedElementsContext) {
        String userText = ctx.buildPrefixedUserContent();
        if (selectedElementsContext == null || selectedElementsContext.isBlank()) {
            return userText;
        }
        return selectedElementsContext + "\n\n" + userText;
    }

    @Override
    public void execute(TurnExecutionContext ctx, Consumer<TurnExecutionHandle> onHandleReady) {
        if (ctx.siteId() == null) {
            throw new IllegalStateException("web_app 会话缺少绑定 siteId：" + ctx.conversationId());
        }
        AtomicReference<AgentRun<AgentEvent>> activeSubRun = new AtomicReference<>();

        String selectedElementsContext = visualSelectionService != null
                ? visualSelectionService.buildWebElementsContext(ctx.userId(), ctx.siteId(), ctx.selections())
                : "";

        TurnBuildContext buildContext = new TurnBuildContext(
                ctx.userId(),
                ctx.conversationId(),
                ctx.turnId(),
                ctx.siteId(),
                ctx.eventMapper(),
                ctx.stopRequested(),
                activeSubRun,
                selectedElementsContext);

        String effectivePrompt = buildEffectiveUserPrompt(ctx, selectedElementsContext);
        HarnessRunSpec spec = new HarnessRunSpec(
                mode(),
                HarnessRunSpec.DEFAULT_PROFILE,
                primaryModelSlot(),
                AgentPromptConstant.WEB_APP_SYSTEM_PROMPT,
                WEB_APP_MAX_ITERS,
                this::createToolkit,
                effectivePrompt,
                runtimeContext -> runtimeContext.put(TurnBuildContext.class, buildContext),
                () -> {
                    AgentRun<AgentEvent> sub = activeSubRun.get();
                    if (sub != null) {
                        sub.interrupt();
                        CompletableFuture.delayedExecutor(HarnessAgentExecutor.CANCEL_FALLBACK_DELAY_MS, TimeUnit.MILLISECONDS)
                                .execute(sub::cancel);
                    }
                });
        harnessExecutor.execute(ctx, spec, onHandleReady);
    }

    @Override
    public void evictStateCache(Long userId, String sessionId) {
        harnessExecutor.evictStateCache(mode(), userId, sessionId);
    }

    @Override
    public void evictStateCache(String agentUserKey, String sessionId) {
        harnessExecutor.evictStateCache(mode(), agentUserKey, sessionId);
    }

    private Toolkit createToolkit() {
        Toolkit toolkit = new Toolkit();
        toolkit.registerAgentTool(buildAndPreviewSiteTool);
        return toolkit;
    }
}
