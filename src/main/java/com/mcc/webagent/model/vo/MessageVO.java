package com.mcc.webagent.model.vo;

import lombok.Data;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * 聊天消息视图对象，由 {@code ChatMessagePO} 属性拷贝生成。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class MessageVO {

    /**
     * 消息主键 ID。
     */
    private Long id;

    /**
     * 所属会话 ID。
     */
    private Long conversationId;

    /**
     * 生成该消息的轮次 ID。
     */
    private Long turnId;

    /**
     * 消息角色编码。
     */
    private String role;

    /**
     * 结构化消息内容块列表。
     */
    private List<Map<String, Object>> blocks;

    /**
     * 纯文本摘要预览。
     */
    private String textPreview;

    /**
     * 结束原因编码。
     */
    private String finishReason;

    /**
     * 是否为 Fork 深拷贝继承的历史消息。
     */
    private Boolean inherited;

    /**
     * 创建时间。
     */
    private OffsetDateTime createdAt;

    /**
     * 助手回复对应轮次的 Token 与耗时统计（用户消息或无消耗历史消息为 {@code null}）。
     */
    private TurnUsageVO usage;
}
