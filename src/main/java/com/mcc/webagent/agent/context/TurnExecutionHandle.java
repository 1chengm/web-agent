package com.mcc.webagent.agent.context;

/**
 * 运行中轮次的中断控制句柄。
 *
 * @author mcc
 * @since 2026-11-24
 */
@FunctionalInterface
public interface TurnExecutionHandle {

    /**
     * 触发协作式中断并停止当前运行的 Agent 与子任务。
     */
    void interrupt();
}
