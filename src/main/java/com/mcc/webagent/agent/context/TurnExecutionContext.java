package com.mcc.webagent.agent.context;

import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.model.dto.VisualSelectionDTO;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import lombok.Builder;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 单轮 Agent 执行上下文（统一通过 Lombok {@link Builder} 装配，消除套娃重载构造器，支持按开闭原则平滑扩展字段）。
 *
 * @param userId                所属用户 ID（DM/Web 为用户本人，IM 群聊为独立系统群服务账号 ID）
 * @param conversationId        会话 ID
 * @param turnId                轮次 ID
 * @param sessionId             AgentScope 会话隔离键
 * @param mode                  交互模式枚举
 * @param siteId                绑定站点 ID（非建站会话为 null）
 * @param userContent           本轮原始用户输入内容
 * @param attachmentIds         本轮用户挂载的参考文档/图片产物 ID 列表（可为空）
 * @param selections            本轮用户在画布中可视化点选的元素/块定位列表（可为空）
 * @param enableThinking        是否开启模型深度思考
 * @param enableWebSearch       是否开启模型内置联网搜索与 {@code web_fetch} 抓取
 * @param eventMapper           SSE 事件映射器
 * @param stopRequested         停止中断标志位
 * @param agentUserKey          AgentScope 记忆/状态隔离键（群聊为 {@code group:{channel}:{groupId}}，DM/Web 回退 {@code String.valueOf(userId)}）
 * @param sourceChannel         消息来源渠道枚举（默认 {@link ChannelTypeEnum#WEB}）
 * @param sourceScope           会话作用域枚举（默认 {@link ChannelChatScopeEnum#DM}）
 * @param disableLongTermMemory 是否物理禁用长期记忆与工作区上下文（群聊为 {@code true}）
 * @param promptPrefix          可选模型输入前缀（如群聊发言人标签，不修改原始 {@code userContent}）
 * @param channelWindow         可选 IM 聊天窗口定位参数（供主干只读任务巡检工具使用）
 * @author mcc
 * @since 2026-11-24
 */
@Builder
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
        ChannelTaskWindowParam channelWindow,
        ModelFactory.ResolvedModel resolvedModel) {

    public TurnExecutionContext {
        attachmentIds = attachmentIds != null ? List.copyOf(attachmentIds) : Collections.emptyList();
        selections = selections != null ? List.copyOf(selections) : Collections.emptyList();
        stopRequested = stopRequested != null ? stopRequested : new AtomicBoolean(false);
        sourceChannel = sourceChannel != null ? sourceChannel : ChannelTypeEnum.WEB;
        sourceScope = sourceScope != null ? sourceScope : ChannelChatScopeEnum.DM;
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
