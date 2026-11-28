package com.mcc.webagent.model.dto;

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
    private OffsetDateTime lastMessageAt;
    private Integer messageCount;
    private Boolean archived;
    private Boolean deleted;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
