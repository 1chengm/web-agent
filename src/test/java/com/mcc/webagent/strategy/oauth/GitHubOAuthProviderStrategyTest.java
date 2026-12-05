package com.mcc.webagent.strategy.oauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.OAuthProviderEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.ExternalHttpClientConfig;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.OAuthUserProfileDTO;
import com.mcc.webagent.rpc.http.ExternalAvatarHttpClient;
import com.mcc.webagent.rpc.http.GitHubOAuthHttpClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.retry.RetryTemplate;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link GitHubOAuthHttpClient}、{@link GitHubOAuthProviderStrategy}、
 * {@link OAuthProviderExecutor} 与 {@link ExternalAvatarHttpClient} 单元测试。
 *
 * @author web-agent
 * @since 2026-12-04
 */
class GitHubOAuthProviderStrategyTest {

    private WebAgentProperties properties;
    private HttpClient httpClient;
    private RetryTemplate retryTemplate;
    private GitHubOAuthProviderStrategy strategy;

    @BeforeEach
    void setUp() {
        properties = new WebAgentProperties();
        properties.getOauth().getGithub().setEnabled(true);
        properties.getOauth().getGithub().setClientId("gh_client_123");
        properties.getOauth().getGithub().setClientSecret("gh_secret_456");
        properties.getOauth().getGithub().setRedirectUri("https://www.epsilon.beauty/oauth/github/callback");
        ObjectMapper objectMapper = new ObjectMapper();
        httpClient = mock(HttpClient.class);
        retryTemplate = ExternalHttpClientConfig.buildRetryTemplate(
                "test-github", 2L, Duration.ofMillis(1), 1.0, Duration.ZERO, Duration.ofMillis(5));

        GitHubOAuthHttpClient gitHubHttpClient = new GitHubOAuthHttpClient(properties, objectMapper, httpClient, retryTemplate);
        strategy = new GitHubOAuthProviderStrategy(properties, gitHubHttpClient);
    }

    @Test
    void buildsAuthorizeUrlWithScopeAndValidatesExecutorEnabledFlag() {
        String url = strategy.buildAuthorizeUrl("state_xyz", strategy.redirectUri());
        assertThat(url).startsWith("https://github.com/login/oauth/authorize?");
        assertThat(url).contains("client_id=gh_client_123");
        assertThat(url).contains("scope=read:user%20user:email");
        assertThat(url).contains("state=state_xyz");
        assertThat(url).contains("redirect_uri=https://www.epsilon.beauty/oauth/github/callback");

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

        OAuthUserProfileDTO profile = strategy.fetchUserProfile("code_1", strategy.redirectUri());

        assertThat(profile.getProvider()).isEqualTo(OAuthProviderEnum.GITHUB.getCode());
        assertThat(profile.getProviderAppId()).isEqualTo("gh_client_123");
        assertThat(profile.getProviderUserId()).isEqualTo("98765");
        assertThat(profile.getProviderUsername()).isEqualTo("octocat");
        assertThat(profile.getProviderNickname()).isEqualTo("The Octocat");
        assertThat(profile.getProviderAvatar()).isEqualTo("https://avatars.githubusercontent.com/u/98765");
        assertThat(profile.getProviderEmail()).isEqualTo("octocat@example.com");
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

        OAuthUserProfileDTO profile = strategy.fetchUserProfile("code_2", strategy.redirectUri());
        assertThat(profile.getProviderEmail()).isNull();
        assertThat(profile.isEmailVerified()).isFalse();
        assertThat(profile.getProviderNickname()).isEqualTo("private_dev");
    }

    @Test
    void externalAvatarHttpClientBlocksSsrfAndReturnsEmptyGracefully() throws Exception {
        ExternalAvatarHttpClient avatarClient = new ExternalAvatarHttpClient(httpClient, retryTemplate);

        assertThat(avatarClient.fetchImage("http://avatars.githubusercontent.com/u/1")).isEmpty();
        assertThat(avatarClient.fetchImage("https://localhost/avatar.png")).isEmpty();
        assertThat(avatarClient.fetchImage("https://127.0.0.1/avatar.png")).isEmpty();
        assertThat(avatarClient.fetchImage("https://169.254.169.254/latest/meta-data")).isEmpty();
        assertThat(avatarClient.fetchImage("https://10.0.0.1/secret.png")).isEmpty();

        verify(httpClient, never()).send(any(HttpRequest.class), any());
    }
}
