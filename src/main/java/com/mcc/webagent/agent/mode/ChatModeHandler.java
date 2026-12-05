package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.context.TurnExecutionHandle;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.function.Consumer;

/**
 * 纯聊天模式（{@code chat}）策略处理器：物理剥离构建/Shell/FS 工具，仅保留用户级跨模式长期记忆与多轮上下文。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
@RequiredArgsConstructor
public class ChatModeHandler implements AgentModeHandler {

    private static final int CHAT_MAX_ITERS = 12;

    private final HarnessAgentExecutor harnessExecutor;

    @Override
    public AgentModeEnum mode() {
        return AgentModeEnum.CHAT;
    }

    @Override
    public void execute(TurnExecutionContext ctx, Consumer<TurnExecutionHandle> onHandleReady) {
        HarnessRunSpec spec = HarnessRunSpec.simple(
                mode(),
                primaryModelSlot(),
                resolveSystemPrompt(ctx),
                CHAT_MAX_ITERS,
                ctx.buildPrefixedUserContent());
        harnessExecutor.execute(ctx, spec, onHandleReady);
    }

    static String resolveSystemPrompt(TurnExecutionContext ctx) {
        if (ctx.disableLongTermMemory()) {
            return AgentPromptConstant.CHAT_GROUP_SYSTEM_PROMPT;
        }
        if (ctx.sourceChannel() != null && ctx.sourceChannel().isImChannel()) {
            return AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT;
        }
        return AgentPromptConstant.CHAT_SYSTEM_PROMPT;
    }

    @Override
    public void evictStateCache(Long userId, String sessionId) {
        harnessExecutor.evictStateCache(mode(), userId, sessionId);
    }

    @Override
    public void evictStateCache(String agentUserKey, String sessionId) {
        harnessExecutor.evictStateCache(mode(), agentUserKey, sessionId);
    }
}
