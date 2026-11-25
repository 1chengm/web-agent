package com.mcc.webagent.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * 系统用户表 {@code sys_user} 数据持久化对象。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@TableName("sys_user")
public class SysUserDO {

    /**
     * 用户主键 ID。
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 唯一登录用户名。
     */
    private String username;

    /**
     * BCrypt 加密后的密码哈希。
     */
    private String passwordHash;

    /**
     * 头像完整访问 URL（MinIO 公网地址），未上传时为 {@code null}。
     */
    private String avatarUrl;

    /**
     * 账号状态（1-正常，0-禁用）。
     */
    private Short status;

    /**
     * 创建时间。
     */
    private OffsetDateTime createdAt;

    /**
     * 最后更新时间。
     */
    private OffsetDateTime updatedAt;
}
