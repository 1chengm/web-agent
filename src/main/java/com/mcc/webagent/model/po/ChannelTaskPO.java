package com.mcc.webagent.model.po;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * IM 窗口轻量任务账本表 {@code channel_task} 数据持久化对象（1 独立作品 = 1 任务卡 {@code #seq} = 1 独立分支会话）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@TableName("channel_task")
public class ChannelTaskPO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String channelType;

    private String appId;

    private String chatScope;

    private String externalChatId;

    private Integer taskSeq;

    private Long ownerUserId;

    private String creatorExternalUid;

    private String creatorLabel;

    private String mode;

    private Long conversationId;

    private String title;

    private String status;

    private String latestSummary;

    private String publicUrl;

    private Long lastTrunkMsgId;

    private Boolean archived;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
