package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 忘记密码：邮箱验证码重置密码请求入参。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
public class ResetPasswordRequest {

    private String email;

    private String code;

    private String newPassword;
}
