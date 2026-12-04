package com.mcc.webagent.model.po;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.mcc.webagent.config.PgJsonbTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.Map;

/**
 * 第三方 OAuth 身份绑定表 {@code user_oauth_identities} 数据持久化对象。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@TableName(value = "user_oauth_identities", autoResultMap = true)
public class UserOAuthIdentityPO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String providerFamily;

    private String provider;

    private String providerAppId;

    private String providerUserId;

    private String unionId;

    private String providerUsername;

    private String providerNickname;

    private String providerAvatar;

    private String providerEmail;

    @TableField(typeHandler = PgJsonbTypeHandler.class)
    private Map<String, Object> rawProfile;

    @TableLogic(value = "0", delval = "1")
    private Short deleteFlag;

    private OffsetDateTime lastLoginAt;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
