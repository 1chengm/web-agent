package com.mcc.webagent.strategy.chat;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.mode.HarnessRunSpec;

/**
 * 纯聊天模式（{@code chat}）渠道场景策略接口：
 * 隔离不同渠道/会话形态（Web 工作台、IM 私聊、IM 群聊及未来扩展渠道）的系统提示词、受控工具集、
 * 运行时上下文注入器与缓存变体标识（{@code profileKey}），消除 {@code ChatModeHandler} 内部 {@code if/else} 膨胀。
 *
 * @author web-agent
 * @since 2026-12-06
 */
public interface ChatSceneStrategy {

    int CHAT_MAX_ITERS = 12;

    /**
     * 当前场景的唯一运行变体标识（同步作为 {@link HarnessRunSpec#profileKey()} 参与 Agent 实例隔离缓存）。
     */
    String profileKey();

    /**
     * 判断当前轮次上下文是否命中该对话场景策略。
     */
    boolean supports(TurnExecutionContext ctx);

    /**
     * 构造该场景对应的 {@link HarnessRunSpec}。
     */
    HarnessRunSpec buildRunSpec(TurnExecutionContext ctx);
}
