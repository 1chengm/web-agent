package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 邮箱验证码免密登录请求入参。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
public class EmailCodeLoginRequest {

    private String email;

    private String code;
}
