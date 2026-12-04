package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 第三方 OAuth 授权跳转地址视图对象。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class OAuthAuthorizeVO {

    private String authorizeUrl;

    private String state;
}
