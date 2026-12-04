package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 邮箱验证码注册请求入参。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
public class EmailRegisterRequest {

    private String email;

    private String code;

    private String password;

    private String nickname;
}
