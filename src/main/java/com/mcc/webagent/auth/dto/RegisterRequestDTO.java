package com.mcc.webagent.auth.dto;

import lombok.Data;

/**
 * 用户注册请求 DTO。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class RegisterRequestDTO {

    /**
     * 注册用户名（全局唯一）。
     */
    private String username;

    /**
     * 原始密码。
     */
    private String password;
}
