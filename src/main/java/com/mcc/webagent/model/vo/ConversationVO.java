package com.mcc.webagent.model.vo;

import lombok.Data;

import java.time.OffsetDateTime;

/**
 * 会话元数据视图对象，由 {@code ChatConversationPO} 属性拷贝生成。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class ConversationVO {

    /**
     * 会话主键 ID。
     */
    private Long id;

    /**
     * 所属用户 ID。
     */
    private Long userId;

    /**
     * AgentScope 领域智能体标识。
     */
    private String agentId;

    /**
     * 交互模式编码。
     */
    private String mode;

    /**
     * 派生来源会话 ID。
     */
    private Long parentConversationId;

    /**
     * 分叉锚点消息 ID（记录从父会话哪条消息分叉而来）。
     */
    private Long forkFromMessageId;

    /**
     * 会话标题。
     */
    private String title;

    /**
     * AgentScope 会话标识（{@code chat-{id}}）。
     */
    private String sessionId;

    /**
     * {@code web_app} 模式绑定的站点 ID（{@code chat} 模式为 {@code null}）。
     */
    private Long siteId;

    /**
     * 来源渠道编码（{@code web} / {@code feishu} / {@code qq_bot} / {@code telegram}）。
     */
    private String sourceChannel;

    /**
     * 来源会话作用域（{@code dm} / {@code group}）。
     */
    private String sourceScope;

    /**
     * 最近消息活跃时间。
     */
    private OffsetDateTime lastMessageAt;

    /**
     * 历史消息总条数。
     */
    private Integer messageCount;

    /**
     * 是否归档。
     */
    private Boolean archived;

    /**
     * 创建时间。
     */
    private OffsetDateTime createdAt;

    /**
     * 最后更新时间。
     */
    private OffsetDateTime updatedAt;
}
