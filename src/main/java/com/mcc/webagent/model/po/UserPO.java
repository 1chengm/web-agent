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
 * 用户表 {@code users} 数据持久化对象。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@TableName("users")
public class UserPO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 登录邮箱（trim + lowercase），纯 OAuth/未来纯手机用户可空。
     */
    private String email;

    /**
     * 邮箱是否已通过验证码或可信 OAuth 验证。
     */
    private Boolean emailVerified;

    /**
     * 预留手机号登录账号。
     */
    private String phone;

    /**
     * 手机号是否已验证。
     */
    private Boolean phoneVerified;

    /**
     * 加盐 PBKDF2-HMAC-SHA256 密码哈希，纯 OAuth/免密用户可空。
     */
    private String passwordHash;

    /**
     * 前端展示昵称（非唯一）。
     */
    private String nickname;

    /**
     * 头像完整访问 URL（优先本平台 MinIO）。
     */
    private String avatarUrl;

    /**
     * 用户默认模型偏好（null 或 'platform' 表示平台默认；'provider:{id}:{modelId}' 表示自定义模型）。
     */
    private String defaultModelRef;

    /**
     * 账号状态（1-正常，0-禁用）。
     */
    private Short status;

    /**
     * 逻辑删除标记（0-未删除，1-已删除）。
     */
    @TableLogic(value = "0", delval = "1")
    private Short deleteFlag;

    /**
     * 最近登录时间。
     */
    private OffsetDateTime lastLoginAt;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private OffsetDateTime updatedAt;
}
