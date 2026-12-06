package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.context.TurnExecutionHandle;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.strategy.chat.ChatSceneExecutor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.function.Consumer;

/**
 * 纯聊天模式（{@code chat}）策略处理器：
 * 委托 {@link ChatSceneExecutor} 按渠道场景（Web / IM 私聊 / IM 群聊及未来扩展）构造 {@link HarnessRunSpec}，
 * 再交由 {@link HarnessAgentExecutor} 统一执行，自身零渠道分支逻辑。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
@RequiredArgsConstructor
public class ChatModeHandler implements AgentModeHandler {

    private final HarnessAgentExecutor harnessExecutor;
    private final ChatSceneExecutor chatSceneExecutor;

    @Override
    public AgentModeEnum mode() {
        return AgentModeEnum.CHAT;
    }

    @Override
    public void execute(TurnExecutionContext ctx, Consumer<TurnExecutionHandle> onHandleReady) {
        HarnessRunSpec spec = chatSceneExecutor.buildRunSpec(ctx);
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
}
