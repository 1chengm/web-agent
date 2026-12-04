package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * QQ 互联 OAuth 2.0 授权码换取访问令牌参数对象。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class QqTokenExchangeParam {

    private String clientId;

    private String clientSecret;

    private String code;

    private String redirectUri;
}
