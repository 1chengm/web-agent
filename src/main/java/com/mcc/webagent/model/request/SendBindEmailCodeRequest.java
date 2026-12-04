package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 已登录态向新邮箱发送绑定验证码请求入参。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
public class SendBindEmailCodeRequest {

    private String email;
}
