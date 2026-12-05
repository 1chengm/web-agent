package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.context.TurnExecutionHandle;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;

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
     * 返回当前模式首选的主模型槽位（默认 {@link ModelSlotEnum#CHAT}，缺失时由基类自动回退至 CHAT）。
     *
     * @return 主模型槽位枚举
     */
    default ModelSlotEnum primaryModelSlot() {
        return ModelSlotEnum.CHAT;
    }

    /**
     * 在工作线程中同步执行单轮对话流，并在可执行中断时回调 {@code onHandleReady}。
     *
     * @param ctx           本轮执行上下文
     * @param onHandleReady 中断句柄回调
     */
    void execute(TurnExecutionContext ctx, Consumer<TurnExecutionHandle> onHandleReady);

    /**
     * 驱逐指定用户与会话在 JVM 内存中的 AgentScope 状态缓存，确保下次运行从持久化存储重新加载。
     *
     * @param userId    所属用户 ID
     * @param sessionId AgentScope 会话标识
     */
    default void evictStateCache(Long userId, String sessionId) {
        if (userId != null) {
            evictStateCache(String.valueOf(userId), sessionId);
        }
    }

    /**
     * 按隔离键 {@code agentUserKey} 与会话标识驱逐 JVM 内存中的 AgentScope 状态缓存。
     *
     * @param agentUserKey AgentScope 用户/群聊隔离键
     * @param sessionId    AgentScope 会话标识
     */
    default void evictStateCache(String agentUserKey, String sessionId) {
    }
}
