package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.context.TurnExecutionHandle;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;

import java.util.function.Consumer;

/**
 * 多模式 Agent 处理器接口，支持插件式扩展 {@code chat} / {@code task} / {@code ppt} 与后续 {@code deep_research}。
 *
 * @author mcc
 * @since 2026-11-24
 */
public interface AgentModeHandler {

    /**
     * 返回当前处理器负责的交互模式。
     */
    AgentModeEnum mode();

    /**
     * 返回对应的 AgentScope {@code agent_id}。
     */
    default String agentId() {
        return mode().getAgentId();
    }

    /**
     * 返回当前模式首选的主模型槽位（默认 {@link ModelSlotEnum#CHAT}，缺失时由 {@code ModelFactory} 统一降级回退）。
     */
    default ModelSlotEnum primaryModelSlot() {
        return ModelSlotEnum.CHAT;
    }

    /**
     * 在工作线程中同步执行单轮对话流，并在可执行中断时回调 {@code onHandleReady}。
     */
    void execute(TurnExecutionContext ctx, Consumer<TurnExecutionHandle> onHandleReady);
}
