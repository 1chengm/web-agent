package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 第三方 OAuth 授权地址构造参数对象。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class OAuthAuthorizeUrlParam {

    private String clientId;

    private String redirectUri;

    private String state;
}
