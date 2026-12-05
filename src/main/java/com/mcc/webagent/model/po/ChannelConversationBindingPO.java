package com.mcc.webagent.model.po;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * IM 聊天窗口与当前活跃 Web 会话指针表 {@code channel_conversation_binding} 数据持久化对象。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@TableName("channel_conversation_binding")
public class ChannelConversationBindingPO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String channelType;

    private String appId;

    private String chatScope;

    private String externalChatId;

    private Long ownerUserId;

    private Long activeConversationId;

    private Long trunkConversationId;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
