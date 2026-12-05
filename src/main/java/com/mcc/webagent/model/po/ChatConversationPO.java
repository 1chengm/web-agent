package com.mcc.webagent.model.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * 会话表 {@code chat_conversation} 数据持久化对象。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@TableName("chat_conversation")
public class ChatConversationPO {

    /**
     * 会话主键 ID。
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 所属用户主键 ID。
     */
    private Long userId;

    /**
     * AgentScope 领域智能体标识（如 chat / web-app）。
     */
    private String agentId;

    /**
     * 会话模式编码（如 chat / web_app）。
     */
    private String mode;

    /**
     * 派生来源会话 ID（非派生会话为空）。
     */
    private Long parentConversationId;

    /**
     * 分叉锚点消息 ID（记录从父会话哪条消息分叉而来）。
     */
    private Long forkFromMessageId;

    /**
     * 会话展示标题。
     */
    private String title;

    /**
     * 派生的 AgentScope 会话标识（格式：{@code chat-{id}}）。
     */
    private String sessionId;

    /**
     * 来源渠道编码（{@code web} / {@code feishu} / {@code qq_bot} / {@code telegram}）。
     */
    private String sourceChannel;

    /**
     * 来源会话作用域（{@code dm} / {@code group}）。
     */
    private String sourceScope;

    /**
     * AgentScope 隔离记忆域键（DM/Web 为空并回退 {@code String.valueOf(userId)}，群聊为 {@code group:{channel}:{groupId}}）。
     */
    private String agentUserKey;

    /**
     * 最近一条消息活跃时间。
     */
    private OffsetDateTime lastMessageAt;

    /**
     * 已持久化消息总条数。
     */
    private Integer messageCount;

    /**
     * 是否归档标志。
     */
    private Boolean archived;

    /**
     * 逻辑删除标志。
     */
    private Boolean deleted;

    /**
     * 创建时间。
     */
    private OffsetDateTime createdAt;

    /**
     * 最后更新时间。
     */
    private OffsetDateTime updatedAt;
}
