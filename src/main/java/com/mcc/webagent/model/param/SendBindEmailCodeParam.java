package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 已登录用户发送绑定/换绑邮箱验证码参数对象。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SendBindEmailCodeParam {

    private Long userId;

    private String email;

    private String clientIp;
}
