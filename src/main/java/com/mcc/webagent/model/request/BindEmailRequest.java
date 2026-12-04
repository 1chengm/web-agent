package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 已登录态绑定或换绑邮箱请求入参。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
public class BindEmailRequest {

    private String email;

    private String code;
}
