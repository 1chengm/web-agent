package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 账号（本期邮箱）+ 密码登录请求入参。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
public class PasswordLoginRequest {

    private String account;

    private String password;
}
