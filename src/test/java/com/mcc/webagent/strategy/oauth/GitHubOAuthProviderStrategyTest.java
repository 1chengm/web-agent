package com.mcc.webagent.strategy.oauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.OAuthProviderEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.OAuthAvatarTransferHelper;
import com.mcc.webagent.service.FileStorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link GitHubOAuthProviderStrategy}、{@link OAuthProviderExecutor} 与 {@link OAuthAvatarTransferHelper} 单元测试。
 *
 * @author web-agent
 * @since 2026-12-04
 */
class GitHubOAuthProviderStrategyTest {

    private WebAgentProperties properties;
    private ObjectMapper objectMapper;
    private HttpClient httpClient;
    private GitHubOAuthProviderStrategy strategy;

    @BeforeEach
    void setUp() {
        properties = new WebAgentProperties();
        properties.getOauth().getGithub().setEnabled(true);
        properties.getOauth().getGithub().setClientId("gh_client_123");
        properties.getOauth().getGithub().setClientSecret("gh_secret_456");
        properties.getOauth().getGithub().setRedirectUri("https://www.epsilon.beauty/oauth/github/callback");
        objectMapper = new ObjectMapper();
        httpClient = mock(HttpClient.class);

        strategy = new GitHubOAuthProviderStrategy(
                properties, objectMapper, httpClient,
                GitHubOAuthProviderStrategy.DEFAULT_AUTHORIZE_ENDPOINT,
                GitHubOAuthProviderStrategy.DEFAULT_TOKEN_ENDPOINT,
                GitHubOAuthProviderStrategy.DEFAULT_USER_ENDPOINT,
                GitHubOAuthProviderStrategy.DEFAULT_EMAILS_ENDPOINT);
    }

    @Test
    void buildsAuthorizeUrlWithScopeAndValidatesExecutorEnabledFlag() {
        String url = strategy.buildAuthorizeUrl("state_xyz", strategy.redirectUri());
        assertThat(url).startsWith("https://github.com/login/oauth/authorize?");
        assertThat(url).contains("client_id=gh_client_123");
        assertThat(url).contains("scope=read%3Auser%20user%3Aemail");
        assertThat(url).contains("state=state_xyz");
        assertThat(url).contains("redirect_uri=https%3A%2F%2Fwww.epsilon.beauty%2Foauth%2Fgithub%2Fcallback");

        OAuthProviderExecutor executor = new OAuthProviderExecutor(List.of(strategy));
        assertThat(executor.resolveEnabled("github")).isSameAs(strategy);
        assertThat(executor.resolveEnabled("GITHUB")).isSameAs(strategy);

        properties.getOauth().getGithub().setEnabled(false);
        assertThatThrownBy(() -> executor.resolveEnabled("github"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.OAUTH_PROVIDER_UNSUPPORTED);

        assertThatThrownBy(() -> executor.resolveEnabled("unknown"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.OAUTH_PROVIDER_UNSUPPORTED);
    }

    @SuppressWarnings("unchecked")
    @Test
    void fetchesProfileAndSelectsOnlyPrimaryVerifiedEmail() throws Exception {
        HttpResponse<String> tokenResp = mock(HttpResponse.class);
        when(tokenResp.statusCode()).thenReturn(200);
        when(tokenResp.body()).thenReturn("{\"access_token\":\"gho_token_abc\",\"token_type\":\"bearer\"}");

        HttpResponse<String> userResp = mock(HttpResponse.class);
        when(userResp.statusCode()).thenReturn(200);
        when(userResp.body()).thenReturn("""
                {"id": 98765, "login": "octocat", "name": "The Octocat", "avatar_url": "https://avatars.githubusercontent.com/u/98765"}
                """);

        HttpResponse<String> emailsResp = mock(HttpResponse.class);
        when(emailsResp.statusCode()).thenReturn(200);
        when(emailsResp.body()).thenReturn("""
                [
                  {"email": "secondary@example.com", "primary": false, "verified": true},
                  {"email": "Unverified@example.com", "primary": true, "verified": false},
                  {"email": "OctoCat@Example.com", "primary": true, "verified": true}
                ]
                """);

        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(tokenResp, userResp, emailsResp);

        OAuthUserProfile profile = strategy.fetchUserProfile("code_1", strategy.redirectUri());

        assertThat(profile.getProvider()).isEqualTo(OAuthProviderEnum.GITHUB);
        assertThat(profile.getProviderAppId()).isEqualTo("gh_client_123");
        assertThat(profile.getProviderUserId()).isEqualTo("98765");
        assertThat(profile.getUsername()).isEqualTo("octocat");
        assertThat(profile.getNickname()).isEqualTo("The Octocat");
        assertThat(profile.getAvatarUrl()).isEqualTo("https://avatars.githubusercontent.com/u/98765");
        assertThat(profile.getEmail()).isEqualTo("octocat@example.com");
        assertThat(profile.isEmailVerified()).isTrue();
        assertThat(profile.getRawProfile()).containsEntry("login", "octocat");
    }

    @SuppressWarnings("unchecked")
    @Test
    void returnsUnverifiedEmailNullWhenNoPrimaryVerifiedEmailExists() throws Exception {
        HttpResponse<String> tokenResp = mock(HttpResponse.class);
        when(tokenResp.statusCode()).thenReturn(200);
        when(tokenResp.body()).thenReturn("{\"access_token\":\"gho_token_abc\"}");

        HttpResponse<String> userResp = mock(HttpResponse.class);
        when(userResp.statusCode()).thenReturn(200);
        when(userResp.body()).thenReturn("{\"id\": 42, \"login\": \"private_dev\"}");

        HttpResponse<String> emailsResp = mock(HttpResponse.class);
        when(emailsResp.statusCode()).thenReturn(200);
        when(emailsResp.body()).thenReturn("[{\"email\":\"a@b.com\",\"primary\":true,\"verified\":false}]");

        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(tokenResp, userResp, emailsResp);

        OAuthUserProfile profile = strategy.fetchUserProfile("code_2", strategy.redirectUri());
        assertThat(profile.getEmail()).isNull();
        assertThat(profile.isEmailVerified()).isFalse();
        assertThat(profile.getNickname()).isEqualTo("private_dev");
    }

    @Test
    void configuresHttpProxyWhenSpecified() {
        properties.getOauth().setHttpProxy("http://127.0.0.1:7890");
        GitHubOAuthProviderStrategy realClientStrategy = new GitHubOAuthProviderStrategy(properties, objectMapper);
        HttpClient built = realClientStrategy.resolveHttpClient();
        assertThat(built.proxy()).isPresent();
    }

    @Test
    void avatarTransferHelperBlocksSsrfAndFallsBackGracefully() {
        FileStorageService storage = mock(FileStorageService.class);
        when(storage.isAvailable()).thenReturn(true);
        OAuthAvatarTransferHelper helper = new OAuthAvatarTransferHelper(storage, properties);

        // 非 HTTPS 被拦截并优雅回退
        assertThat(helper.transferOrFallback("http://avatars.githubusercontent.com/u/1"))
                .isEqualTo("http://avatars.githubusercontent.com/u/1");
        // 回环 / 私网 / 云元数据地址被拦截并优雅回退
        assertThat(helper.transferOrFallback("https://localhost/avatar.png"))
                .isEqualTo("https://localhost/avatar.png");
        assertThat(helper.transferOrFallback("https://127.0.0.1/avatar.png"))
                .isEqualTo("https://127.0.0.1/avatar.png");
        assertThat(helper.transferOrFallback("https://169.254.169.254/latest/meta-data"))
                .isEqualTo("https://169.254.169.254/latest/meta-data");
        assertThat(helper.transferOrFallback("https://10.0.0.1/secret.png"))
                .isEqualTo("https://10.0.0.1/secret.png");

        verify(storage, never()).uploadBytes(any(), any(), any(), any(), any());
    }
}
