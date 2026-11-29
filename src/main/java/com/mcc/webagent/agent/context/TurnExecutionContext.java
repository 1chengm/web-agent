package com.mcc.webagent.agent.context;

import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.model.dto.VisualSelectionDTO;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 单轮 Agent 执行上下文。
 *
 * @param userId          所属用户 ID
 * @param conversationId  会话 ID
 * @param turnId          轮次 ID
 * @param sessionId       AgentScope 会话隔离键
 * @param mode            交互模式枚举
 * @param siteId          绑定站点 ID（非 {@code web_app} 模式为 null）
 * @param userContent     本轮用户输入内容
 * @param attachmentIds   本轮用户挂载的参考文档产物 ID 列表（可为空）
 * @param selections      本轮用户在画布中可视化点选的元素/块定位列表（可为空）
 * @param enableThinking  是否开启模型深度思考（默认 {@code true}）
 * @param enableWebSearch 是否开启模型内置联网搜索与 {@code web_fetch} 抓取（默认 {@code false}）
 * @param eventMapper     SSE 事件映射器
 * @param stopRequested   停止中断标志位
 * @author mcc
 * @since 2026-11-24
 */
public record TurnExecutionContext(
        Long userId,
        Long conversationId,
        Long turnId,
        String sessionId,
        AgentModeEnum mode,
        Long siteId,
        String userContent,
        List<Long> attachmentIds,
        List<VisualSelectionDTO> selections,
        boolean enableThinking,
        boolean enableWebSearch,
        AgentEventMapper eventMapper,
        AtomicBoolean stopRequested) {

    public TurnExecutionContext {
        attachmentIds = attachmentIds != null ? List.copyOf(attachmentIds) : Collections.emptyList();
        selections = selections != null ? List.copyOf(selections) : Collections.emptyList();
    }

    public TurnExecutionContext(
            Long userId,
            Long conversationId,
            Long turnId,
            String sessionId,
            AgentModeEnum mode,
            Long siteId,
            String userContent,
            List<Long> attachmentIds,
            List<VisualSelectionDTO> selections,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested) {
        this(userId, conversationId, turnId, sessionId, mode, siteId, userContent,
                attachmentIds, selections, true, false, eventMapper, stopRequested);
    }

    public TurnExecutionContext(
            Long userId,
            Long conversationId,
            Long turnId,
            String sessionId,
            AgentModeEnum mode,
            Long siteId,
            String userContent,
            List<Long> attachmentIds,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested) {
        this(userId, conversationId, turnId, sessionId, mode, siteId, userContent,
                attachmentIds, Collections.emptyList(), true, false, eventMapper, stopRequested);
    }

    public TurnExecutionContext(
            Long userId,
            Long conversationId,
            Long turnId,
            String sessionId,
            AgentModeEnum mode,
            Long siteId,
            String userContent,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested) {
        this(userId, conversationId, turnId, sessionId, mode, siteId, userContent,
                Collections.emptyList(), Collections.emptyList(), true, false, eventMapper, stopRequested);
    }
}
