package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * GitHub OAuth 授权码换取访问令牌参数对象。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class GitHubTokenExchangeParam {

    private String clientId;

    private String clientSecret;

    private String code;

    private String redirectUri;
}
