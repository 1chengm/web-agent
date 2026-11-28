package com.mcc.webagent.model.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.mcc.webagent.config.PgJsonbTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * 聊天消息表 {@code chat_message} 数据持久化对象。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@TableName(value = "chat_message", autoResultMap = true)
public class ChatMessagePO {

    /**
     * 消息主键 ID。
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 所属会话 ID。
     */
    private Long conversationId;

    /**
     * 关联轮次 ID。
     */
    private Long turnId;

    /**
     * 消息角色（user / assistant / system / tool）。
     */
    private String role;

    /**
     * 结构化消息块列表（JSONB 持久化存储）。
     */
    @TableField(typeHandler = PgJsonbTypeHandler.class)
    private List<Map<String, Object>> blocks;

    /**
     * 纯文本摘要，用于搜索与降级展示。
     */
    private String textPreview;

    /**
     * 结束原因（stop / interrupted / error）。
     */
    private String finishReason;

    /**
     * 是否为 Fork 深拷贝继承自父会话的历史消息。
     */
    private Boolean inherited;

    /**
     * 创建时间。
     */
    private OffsetDateTime createdAt;
}
