package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 公开场景发送邮箱验证码请求入参（{@code REGISTER} / {@code LOGIN} / {@code RESET_PASSWORD}）。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
public class SendEmailCodeRequest {

    private String email;

    private String purpose;
}
