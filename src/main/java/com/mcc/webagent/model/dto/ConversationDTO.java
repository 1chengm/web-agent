package com.mcc.webagent.model.dto;

import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * 会话元数据跨 Service 传输对象（隔离 {@code ChatConversationPO} 持久化实体）。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Data
public class ConversationDTO {

    private Long id;
    private Long userId;
    private String agentId;
    private String mode;
    private Long parentConversationId;
    private Long forkFromMessageId;
    private String title;
    private String sessionId;
    private String sourceChannel;
    private String sourceScope;
    private String agentUserKey;
    private OffsetDateTime lastMessageAt;
    private Integer messageCount;
    private Boolean archived;
    private Boolean deleted;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;

    /**
     * 解析当前会话对应的 AgentScope {@code userId} 记忆隔离键（单一事实来源）：
     * 群聊返回显式 {@code agentUserKey}，DM/Web 回退 {@code String.valueOf(userId)}。
     */
    public String resolveAgentUserKey() {
        if (agentUserKey != null && !agentUserKey.isBlank()) {
            return agentUserKey.trim();
        }
        return userId != null ? String.valueOf(userId) : "";
    }

    /**
     * 判断当前会话是否属于 IM 群聊作用域。
     */
    public boolean isGroupScope() {
        return ChannelChatScopeEnum.GROUP.matches(sourceScope);
    }

    /**
     * 解析当前会话来源渠道枚举（缺省回退 {@link ChannelTypeEnum#WEB}）。
     */
    public ChannelTypeEnum resolveSourceChannel() {
        return ChannelTypeEnum.fromCode(sourceChannel).orElse(ChannelTypeEnum.WEB);
    }

    /**
     * 解析当前会话来源作用域枚举（缺省回退 {@link ChannelChatScopeEnum#DM}）。
     */
    public ChannelChatScopeEnum resolveSourceScope() {
        return ChannelChatScopeEnum.fromCode(sourceScope).orElse(ChannelChatScopeEnum.DM);
    }
}
