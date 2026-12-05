package com.mcc.webagent.model.po;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * IM 渠道外部身份绑定表 {@code channel_user_identity} 数据持久化对象。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@TableName("channel_user_identity")
public class ChannelUserIdentityPO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String channelType;

    private String appId;

    private String identityScope;

    private String externalGroupId;

    private String externalUserId;

    private String unionId;

    private String externalNickname;

    @TableLogic(value = "0", delval = "1")
    private Short deleteFlag;

    private OffsetDateTime lastActiveAt;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
