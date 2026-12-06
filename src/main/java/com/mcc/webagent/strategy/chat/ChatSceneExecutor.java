package com.mcc.webagent.strategy.chat;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.mode.HarnessRunSpec;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 纯聊天模式渠道场景策略路由执行器：按优先级匹配已注册的 {@link ChatSceneStrategy} 并构造 {@link HarnessRunSpec}。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Component
@RequiredArgsConstructor
public class ChatSceneExecutor {

    private final List<ChatSceneStrategy> strategies;

    /**
     * 解析当前轮次命中的对话场景策略。
     */
    public ChatSceneStrategy resolve(TurnExecutionContext ctx) {
        if (strategies != null) {
            for (ChatSceneStrategy strategy : strategies) {
                if (strategy != null && strategy.supports(ctx)) {
                    return strategy;
                }
            }
        }
        throw new IllegalStateException("未找到匹配的 ChatSceneStrategy：channel="
                + (ctx != null ? ctx.sourceChannel() : null)
                + ", disableLtm=" + (ctx != null && ctx.disableLongTermMemory()));
    }

    /**
     * 一步路由并构建当前轮次的 {@link HarnessRunSpec}。
     */
    public HarnessRunSpec buildRunSpec(TurnExecutionContext ctx) {
        return resolve(ctx).buildRunSpec(ctx);
    }
}
