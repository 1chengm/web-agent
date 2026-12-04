package com.mcc.webagent.strategy.oauth;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.OAuthProviderEnum;
import com.mcc.webagent.common.enums.OAuthProviderFamilyEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.UserValidationUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.OAuthUserProfileDTO;
import com.mcc.webagent.model.param.OAuthAuthorizeUrlParam;
import com.mcc.webagent.model.param.QqTokenExchangeParam;
import com.mcc.webagent.model.param.QqUserInfoParam;
import com.mcc.webagent.rpc.http.QqOAuthHttpClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * QQ 互联网站应用 OAuth 2.0 授权策略实现（{@code provider = QQ}）。
 * 专注渠道配置校验与内部 {@link OAuthUserProfileDTO} 领域 DTO 映射，底层 HTTP 协议全部委托给 {@link QqOAuthHttpClient}。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Component
@RequiredArgsConstructor
public class QqOAuthProviderStrategy implements OAuthProviderStrategy {

    private final WebAgentProperties properties;
    private final QqOAuthHttpClient qqOAuthHttpClient;

    @Override
    public OAuthProviderEnum provider() {
        return OAuthProviderEnum.QQ;
    }

    @Override
    public OAuthProviderFamilyEnum family() {
        return OAuthProviderFamilyEnum.QQ;
    }

    @Override
    public boolean isEnabled() {
        WebAgentProperties.OAuth.Qq qq = qqProps();
        return qq != null
                && qq.isEnabled()
                && StringUtils.hasText(qq.getClientId())
                && StringUtils.hasText(qq.getClientSecret())
                && StringUtils.hasText(qq.getRedirectUri());
    }

    @Override
    public String appId() {
        WebAgentProperties.OAuth.Qq qq = qqProps();
        return qq != null && qq.getClientId() != null ? qq.getClientId().trim() : "";
    }

    @Override
    public String redirectUri() {
        WebAgentProperties.OAuth.Qq qq = qqProps();
        return qq != null && qq.getRedirectUri() != null ? qq.getRedirectUri().trim() : "";
    }

    @Override
    public String buildAuthorizeUrl(String state, String redirectUri) {
        return qqOAuthHttpClient.buildAuthorizeUrl(
                new OAuthAuthorizeUrlParam(appId(), redirectUri, state));
    }

    @Override
    public OAuthUserProfileDTO fetchUserProfile(String code, String redirectUri) {
        if (!isEnabled()) {
            throw BusinessException.of(ErrorCodeEnum.OAUTH_PROVIDER_UNSUPPORTED);
        }
        WebAgentProperties.OAuth.Qq qq = qqProps();
        String clientId = qq.getClientId().trim();
        String accessToken = qqOAuthHttpClient.exchangeAccessToken(new QqTokenExchangeParam(
                clientId, qq.getClientSecret().trim(), code.trim(), redirectUri));
        QqOAuthHttpClient.QqOpenIdInfo openIdInfo = qqOAuthHttpClient.fetchOpenId(accessToken, qq.isUnionIdEnabled());
        Map<String, Object> rawUser = qqOAuthHttpClient.fetchUserInfo(
                new QqUserInfoParam(accessToken, clientId, openIdInfo.openId()));

        String nickname = asTrimmedString(rawUser.get("nickname"));
        String avatarUrl = normalizeAvatarHttps(resolveBestAvatarUrl(rawUser));

        Map<String, Object> mergedRawProfile = new LinkedHashMap<>(rawUser);
        mergedRawProfile.put("openid", openIdInfo.openId());
        if (StringUtils.hasText(openIdInfo.unionId())) {
            mergedRawProfile.put("unionid", openIdInfo.unionId());
        }

        return OAuthUserProfileDTO.builder()
                .providerFamily(family().getCode())
                .provider(provider().getCode())
                .providerAppId(clientId)
                .providerUserId(openIdInfo.openId())
                .unionId(openIdInfo.unionId())
                .providerUsername(null)
                .providerNickname(UserValidationUtils.truncate(nickname, 128))
                .providerAvatar(UserValidationUtils.truncate(avatarUrl, 512))
                .providerEmail(null)
                .emailVerified(false)
                .rawProfile(mergedRawProfile)
                .build();
    }

    private WebAgentProperties.OAuth.Qq qqProps() {
        return properties != null && properties.getOauth() != null
                ? properties.getOauth().getQq()
                : null;
    }

    private static String resolveBestAvatarUrl(Map<String, Object> rawUser) {
        String[] candidates = {
                "figureurl_qq_2",
                "figureurl_qq",
                "figureurl_qq_1",
                "figureurl_2",
                "figureurl_1",
                "figureurl"
        };
        for (String key : candidates) {
            String url = asTrimmedString(rawUser.get(key));
            if (StringUtils.hasText(url)) {
                return url;
            }
        }
        return null;
    }

    private static String normalizeAvatarHttps(String url) {
        if (!StringUtils.hasText(url)) {
            return null;
        }
        String trimmed = url.trim();
        if (trimmed.toLowerCase(Locale.ROOT).startsWith("http://")) {
            return "https://" + trimmed.substring("http://".length());
        }
        return trimmed;
    }

    private static String asTrimmedString(Object value) {
        if (value == null) {
            return null;
        }
        String str = String.valueOf(value).trim();
        return str.isEmpty() ? null : str;
    }
}
