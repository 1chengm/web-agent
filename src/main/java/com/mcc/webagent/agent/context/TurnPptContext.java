package com.mcc.webagent.agent.context;

import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.model.ModelFactory;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 注入至 AgentScope {@code RuntimeContext} 的单轮 PPT 工具执行上下文。
 *
 * @param userId         所属用户 ID
 * @param conversationId 当前会话 ID
 * @param turnId         当前轮次 ID
 * @param attachmentIds  本轮用户挂载的参考文档产物 ID 列表
 * @param eventMapper    SSE 事件映射器
 * @param stopRequested  停止中断标志位
 * @author web-agent
 * @since 2026-11-28
 */
public record TurnPptContext(
        Long userId,
        Long conversationId,
        Long turnId,
        List<Long> attachmentIds,
        AgentEventMapper eventMapper,
        AtomicBoolean stopRequested,
        ModelFactory.ResolvedModel resolvedModel) {

    public TurnPptContext(
            Long userId,
            Long conversationId,
            Long turnId,
            List<Long> attachmentIds,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested) {
        this(userId, conversationId, turnId, attachmentIds, eventMapper, stopRequested, null);
    }

    public TurnPptContext {
        attachmentIds = attachmentIds != null ? List.copyOf(attachmentIds) : Collections.emptyList();
    }
}
