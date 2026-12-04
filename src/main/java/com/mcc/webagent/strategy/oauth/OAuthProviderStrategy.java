package com.mcc.webagent.strategy.oauth;

import com.mcc.webagent.common.enums.OAuthProviderEnum;
import com.mcc.webagent.common.enums.OAuthProviderFamilyEnum;

/**
 * 第三方 OAuth 2.0 授权渠道策略接口。
 *
 * @author web-agent
 * @since 2026-12-04
 */
public interface OAuthProviderStrategy {

    OAuthProviderEnum provider();

    OAuthProviderFamilyEnum family();

    boolean isEnabled();

    String appId();

    String redirectUri();

    String buildAuthorizeUrl(String state, String redirectUri);

    OAuthUserProfile fetchUserProfile(String code, String redirectUri);
}
