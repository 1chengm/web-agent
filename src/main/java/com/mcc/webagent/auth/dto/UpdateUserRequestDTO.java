package com.mcc.webagent.auth.dto;

import lombok.Data;

/**
 * 修改个人资料请求入参：仅允许修改用户名与头像 URL（暂不支持修改密码）。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class UpdateUserRequestDTO {

    /**
     * 新用户名，为空表示不修改（1-64 个字符，全局唯一）。
     */
    private String username;

    /**
     * 新头像完整访问 URL，为空表示不修改；传空字符串表示清除头像。
     */
    private String avatarUrl;
}