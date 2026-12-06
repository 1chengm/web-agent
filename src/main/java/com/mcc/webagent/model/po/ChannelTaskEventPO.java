package com.mcc.webagent.model.po;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * IM 窗口跨分支只追加控制面活动事件表 {@code channel_task_event} 持久化实体。
 * 记录每个分支任务的派发指令、阶段交付、发布、停止与失败事实，供 Router 与主干 Chat 实时感知。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Data
@TableName("channel_task_event")
public class ChannelTaskEventPO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String channelType;

    private String appId;

    private String chatScope;

    private String externalChatId;

    private Long taskId;

    private Integer taskSeq;

    private String mode;

    private String eventType;

    private String actorLabel;

    private String summary;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;
}
