package com.mcc.webagent.auth.dto;

import lombok.Data;

/**
 * 用户登录请求 DTO。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class LoginRequestDTO {

    /**
     * 登录用户名。
     */
    private String username;

    /**
     * 原始登录密码。
     */
    private String password;
}
