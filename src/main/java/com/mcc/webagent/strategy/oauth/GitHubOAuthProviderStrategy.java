package com.mcc.webagent.strategy.oauth;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.OAuthProviderEnum;
import com.mcc.webagent.common.enums.OAuthProviderFamilyEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.UserValidationUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.OAuthUserProfileDTO;
import com.mcc.webagent.model.param.GitHubTokenExchangeParam;
import com.mcc.webagent.model.param.OAuthAuthorizeUrlParam;
import com.mcc.webagent.rpc.http.GitHubOAuthHttpClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Collections;
import java.util.Map;

/**
 * GitHub OAuth 2.0 授权策略实现（{@code provider = GITHUB}）。
 * 专注渠道配置校验与内部 {@link OAuthUserProfileDTO} 领域 DTO 映射，底层 HTTP 协议全部委托给 {@link GitHubOAuthHttpClient}。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Component
@RequiredArgsConstructor
public class GitHubOAuthProviderStrategy implements OAuthProviderStrategy {

    private final WebAgentProperties properties;
    private final GitHubOAuthHttpClient gitHubOAuthHttpClient;

    @Override
    public OAuthProviderEnum provider() {
        return OAuthProviderEnum.GITHUB;
    }

    @Override
    public OAuthProviderFamilyEnum family() {
        return OAuthProviderFamilyEnum.GITHUB;
    }

    @Override
    public boolean isEnabled() {
        WebAgentProperties.OAuth.Github gh = githubProps();
        return gh != null
                && gh.isEnabled()
                && StringUtils.hasText(gh.getClientId())
                && StringUtils.hasText(gh.getClientSecret())
                && StringUtils.hasText(gh.getRedirectUri());
    }

    @Override
    public String appId() {
        WebAgentProperties.OAuth.Github gh = githubProps();
        return gh != null && gh.getClientId() != null ? gh.getClientId().trim() : "";
    }

    @Override
    public String redirectUri() {
        WebAgentProperties.OAuth.Github gh = githubProps();
        return gh != null && gh.getRedirectUri() != null ? gh.getRedirectUri().trim() : "";
    }

    @Override
    public String buildAuthorizeUrl(String state, String redirectUri) {
        return gitHubOAuthHttpClient.buildAuthorizeUrl(
                new OAuthAuthorizeUrlParam(appId(), redirectUri, state));
    }

    @Override
    public OAuthUserProfileDTO fetchUserProfile(String code, String redirectUri) {
        if (!isEnabled()) {
            throw BusinessException.of(ErrorCodeEnum.OAUTH_PROVIDER_UNSUPPORTED);
        }
        WebAgentProperties.OAuth.Github gh = githubProps();
        String accessToken = gitHubOAuthHttpClient.exchangeAccessToken(new GitHubTokenExchangeParam(
                gh.getClientId().trim(), gh.getClientSecret().trim(), code.trim(), redirectUri));
        Map<String, Object> rawUser = gitHubOAuthHttpClient.fetchUser(accessToken);

        Object rawId = rawUser.get("id");
        if (rawId == null || !StringUtils.hasText(String.valueOf(rawId))) {
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "GitHub 用户信息缺少唯一 ID");
        }
        String login = asTrimmedString(rawUser.get("login"));
        String name = asTrimmedString(rawUser.get("name"));
        String verifiedEmail = gitHubOAuthHttpClient.fetchPrimaryVerifiedEmail(accessToken);
        boolean emailVerified = StringUtils.hasText(verifiedEmail);

        return OAuthUserProfileDTO.builder()
                .providerFamily(family().getCode())
                .provider(provider().getCode())
                .providerAppId(appId())
                .providerUserId(String.valueOf(rawId).trim())
                .unionId(null)
                .providerUsername(UserValidationUtils.truncate(login, 128))
                .providerNickname(UserValidationUtils.truncate(name != null ? name : login, 128))
                .providerAvatar(UserValidationUtils.truncate(asTrimmedString(rawUser.get("avatar_url")), 512))
                .providerEmail(emailVerified ? UserValidationUtils.truncate(verifiedEmail, 255) : null)
                .emailVerified(emailVerified)
                .rawProfile(rawUser != null ? rawUser : Collections.emptyMap())
                .build();
    }

    private WebAgentProperties.OAuth.Github githubProps() {
        return properties != null && properties.getOauth() != null
                ? properties.getOauth().getGithub()
                : null;
    }

    private static String asTrimmedString(Object value) {
        if (value == null) {
            return null;
        }
        String str = String.valueOf(value).trim();
        return str.isEmpty() ? null : str;
    }
}
