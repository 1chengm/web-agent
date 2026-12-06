package com.mcc.webagent.agent.context;

import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.model.dto.VisualSelectionDTO;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 单轮 Agent 执行上下文。
 *
 * @param userId                所属用户 ID（DM/Web 为用户本人，IM 群聊为独立系统群服务账号 ID）
 * @param conversationId        会话 ID
 * @param turnId                轮次 ID
 * @param sessionId             AgentScope 会话隔离键
 * @param mode                  交互模式枚举
 * @param siteId                绑定站点 ID（非 {@code web_app} 模式为 null）
 * @param userContent           本轮原始用户输入内容
 * @param attachmentIds         本轮用户挂载的参考文档产物 ID 列表（可为空）
 * @param selections            本轮用户在画布中可视化点选的元素/块定位列表（可为空）
 * @param enableThinking        是否开启模型深度思考（默认 {@code true}）
 * @param enableWebSearch       是否开启模型内置联网搜索与 {@code web_fetch} 抓取（默认 {@code true}）
 * @param eventMapper           SSE 事件映射器
 * @param stopRequested         停止中断标志位
 * @param agentUserKey          AgentScope 记忆/状态隔离键（群聊为 {@code group:{channel}:{groupId}}，DM/Web 回退 {@code String.valueOf(userId)}）
 * @param sourceChannel         消息来源渠道枚举（默认 {@link ChannelTypeEnum#WEB}）
 * @param sourceScope           会话作用域枚举（默认 {@link ChannelChatScopeEnum#DM}）
 * @param disableLongTermMemory 是否物理禁用长期记忆与工作区上下文（群聊为 {@code true}）
 * @param promptPrefix          可选模型输入前缀（如群聊 3 级发言人标签 {@code [发言人: xxx] }，不修改原始 {@code userContent}）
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
        AtomicBoolean stopRequested,
        String agentUserKey,
        ChannelTypeEnum sourceChannel,
        ChannelChatScopeEnum sourceScope,
        boolean disableLongTermMemory,
        String promptPrefix,
        ChannelTaskWindowParam channelWindow) {

    public TurnExecutionContext {
        attachmentIds = attachmentIds != null ? List.copyOf(attachmentIds) : Collections.emptyList();
        selections = selections != null ? List.copyOf(selections) : Collections.emptyList();
        sourceChannel = sourceChannel != null ? sourceChannel : ChannelTypeEnum.WEB;
        sourceScope = sourceScope != null ? sourceScope : ChannelChatScopeEnum.DM;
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
            boolean enableThinking,
            boolean enableWebSearch,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested,
            String agentUserKey,
            ChannelTypeEnum sourceChannel,
            ChannelChatScopeEnum sourceScope,
            boolean disableLongTermMemory,
            String promptPrefix) {
        this(userId, conversationId, turnId, sessionId, mode, siteId, userContent,
                attachmentIds, selections, enableThinking, enableWebSearch, eventMapper, stopRequested,
                agentUserKey, sourceChannel, sourceScope, disableLongTermMemory, promptPrefix, null);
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
            boolean enableThinking,
            boolean enableWebSearch,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested) {
        this(userId, conversationId, turnId, sessionId, mode, siteId, userContent,
                attachmentIds, selections, enableThinking, enableWebSearch, eventMapper, stopRequested,
                null, ChannelTypeEnum.WEB, ChannelChatScopeEnum.DM, false, null);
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
                attachmentIds, selections, true, true, eventMapper, stopRequested,
                null, ChannelTypeEnum.WEB, ChannelChatScopeEnum.DM, false, null);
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
                attachmentIds, Collections.emptyList(), true, true, eventMapper, stopRequested,
                null, ChannelTypeEnum.WEB, ChannelChatScopeEnum.DM, false, null);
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
                Collections.emptyList(), Collections.emptyList(), true, true, eventMapper, stopRequested,
                null, ChannelTypeEnum.WEB, ChannelChatScopeEnum.DM, false, null);
    }

    /**
     * 解析实际传入 AgentScope {@code RuntimeContext.userId} 的记忆与状态隔离键。
     */
    public String resolveAgentUserKey() {
        if (agentUserKey != null && !agentUserKey.isBlank()) {
            return agentUserKey.trim();
        }
        return userId != null ? String.valueOf(userId) : "";
    }

    /**
     * 拼装带可选 {@code promptPrefix} 的模型输入文本（不改变原始落盘的 {@code userContent}）。
     */
    public String buildPrefixedUserContent() {
        String raw = userContent != null ? userContent : "";
        if (promptPrefix == null || promptPrefix.isBlank()) {
            return raw;
        }
        return promptPrefix + raw;
    }
}
