package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 修改个人资料请求入参：仅允许修改用户名与头像 URL。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class UpdateUserRequest {

    /**
     * 新用户名，为空表示不修改（1-64 个字符，全局唯一）。
     */
    private String username;

    /**
     * 新头像完整访问 URL，为空表示不修改；传空字符串表示清除头像。
     */
    private String avatarUrl;
}
