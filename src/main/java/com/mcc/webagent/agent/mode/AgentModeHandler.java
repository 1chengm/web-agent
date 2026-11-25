package com.mcc.webagent.agent.mode;

import com.mcc.webagent.common.enums.AgentModeEnum;

import java.util.function.Consumer;

/**
 * 多模式 Agent 处理器接口，支持插件式扩展 {@code chat} / {@code web_app} / 后期 {@code ppt} 与 {@code deep_research}。
 *
 * @author mcc
 * @since 2026-11-24
 */
public interface AgentModeHandler {

    /**
     * 返回当前处理器负责的交互模式。
     *
     * @return 交互模式枚举
     */
    AgentModeEnum mode();

    /**
     * 返回对应的 AgentScope {@code agent_id}。
     *
     * @return agentId 标识
     */
    default String agentId() {
        return mode().getAgentId();
    }

    /**
     * 在工作线程中同步执行单轮对话流，并在可执行中断时回调 {@code onHandleReady}。
     *
     * @param ctx           本轮执行上下文
     * @param onHandleReady 中断句柄回调
     */
    void execute(TurnExecutionContext ctx, Consumer<TurnExecutionHandle> onHandleReady);
}
