package com.mcc.webagent.strategy.oauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.OAuthProviderEnum;
import com.mcc.webagent.common.enums.OAuthProviderFamilyEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.ExternalHttpClientConfig;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.OAuthUserProfileDTO;
import com.mcc.webagent.rpc.http.QqOAuthHttpClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link QqOAuthHttpClient} 与 {@link QqOAuthProviderStrategy} 单元测试。
 *
 * @author web-agent
 * @since 2026-12-05
 */
class QqOAuthProviderStrategyTest {

    private WebAgentProperties properties;
    private HttpClient httpClient;
    private QqOAuthProviderStrategy strategy;

    @BeforeEach
    void setUp() {
        properties = new WebAgentProperties();
        properties.getOauth().getQq().setEnabled(true);
        properties.getOauth().getQq().setClientId("102030405");
        properties.getOauth().getQq().setClientSecret("qq_app_key_secret");
        properties.getOauth().getQq().setRedirectUri("https://www.epsilon.beauty/oauth/qq/callback");
        properties.getOauth().getQq().setUnionIdEnabled(false);

        ObjectMapper objectMapper = new ObjectMapper();
        httpClient = mock(HttpClient.class);
        RetryTemplate retryTemplate = ExternalHttpClientConfig.buildRetryTemplate(
                "test-qq-oauth", 2L, Duration.ofMillis(1), 1.0, Duration.ZERO, Duration.ofMillis(5));
        QqOAuthHttpClient qqHttpClient = new QqOAuthHttpClient(properties, objectMapper, httpClient, retryTemplate);
        strategy = new QqOAuthProviderStrategy(properties, qqHttpClient);
    }

    @Test
    void buildsAuthorizeUrlAndResolvesThroughExecutor() {
        String url = strategy.buildAuthorizeUrl("state_qq_1", strategy.redirectUri());
        assertThat(url).startsWith("https://graph.qq.com/oauth2.0/authorize?");
        assertThat(url).contains("response_type=code");
        assertThat(url).contains("client_id=102030405");
        assertThat(url).contains("redirect_uri=https%3A%2F%2Fwww.epsilon.beauty%2Foauth%2Fqq%2Fcallback");
        assertThat(url).contains("state=state_qq_1");
        assertThat(url).contains("scope=get_user_info");

        OAuthProviderExecutor executor = new OAuthProviderExecutor(List.of(strategy));
        assertThat(executor.resolveEnabled("qq")).isSameAs(strategy);
        assertThat(executor.resolveEnabled("QQ")).isSameAs(strategy);

        properties.getOauth().getQq().setEnabled(false);
        assertThatThrownBy(() -> executor.resolveEnabled("qq"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.OAUTH_PROVIDER_UNSUPPORTED);
    }

    @SuppressWarnings("unchecked")
    @Test
    void fetchesProfileWithJsonResponsesAndUpgradesAvatarToHttpsWithoutUnionIdFlag() throws Exception {
        HttpResponse<String> tokenResp = mock(HttpResponse.class);
        when(tokenResp.statusCode()).thenReturn(200);
        when(tokenResp.body()).thenReturn("{\"access_token\":\"qq_token_abc\",\"expires_in\":\"7776000\"}");

        HttpResponse<String> meResp = mock(HttpResponse.class);
        when(meResp.statusCode()).thenReturn(200);
        when(meResp.body()).thenReturn("{\"client_id\":\"102030405\",\"openid\":\"OPENID_ABCDEF123456\"}");

        HttpResponse<String> infoResp = mock(HttpResponse.class);
        when(infoResp.statusCode()).thenReturn(200);
        when(infoResp.body()).thenReturn("""
                {
                  "ret": 0,
                  "msg": "",
                  "nickname": "企鹅小助手",
                  "figureurl_qq_1": "http://thirdqq.qlogo.cn/g?b=oidb&k=small&s=40",
                  "figureurl_qq_2": "http://thirdqq.qlogo.cn/g?b=oidb&k=large&s=100"
                }
                """);

        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(tokenResp, meResp, infoResp);

        OAuthUserProfileDTO profile = strategy.fetchUserProfile("qq_code_1", strategy.redirectUri());

        assertThat(profile.getProviderFamily()).isEqualTo(OAuthProviderFamilyEnum.QQ.getCode());
        assertThat(profile.getProvider()).isEqualTo(OAuthProviderEnum.QQ.getCode());
        assertThat(profile.getProviderAppId()).isEqualTo("102030405");
        assertThat(profile.getProviderUserId()).isEqualTo("OPENID_ABCDEF123456");
        assertThat(profile.getUnionId()).isNull();
        assertThat(profile.getProviderUsername()).isNull();
        assertThat(profile.getProviderNickname()).isEqualTo("企鹅小助手");
        assertThat(profile.getProviderAvatar()).isEqualTo("https://thirdqq.qlogo.cn/g?b=oidb&k=large&s=100");
        assertThat(profile.getProviderEmail()).isNull();
        assertThat(profile.isEmailVerified()).isFalse();
        assertThat(profile.getRawProfile()).containsEntry("openid", "OPENID_ABCDEF123456");

        ArgumentCaptor<HttpRequest> reqCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient, times(3)).send(reqCaptor.capture(), any());
        String meUrl = reqCaptor.getAllValues().get(1).uri().toString();
        assertThat(meUrl).startsWith("https://graph.qq.com/oauth2.0/me?");
        assertThat(meUrl).doesNotContain("unionid=1");
    }

    @SuppressWarnings("unchecked")
    @Test
    void handlesFormEncodedTokenJsonpOpenIdAndOptionalUnionId() throws Exception {
        properties.getOauth().getQq().setUnionIdEnabled(true);

        HttpResponse<String> tokenResp = mock(HttpResponse.class);
        when(tokenResp.statusCode()).thenReturn(200);
        when(tokenResp.body()).thenReturn("access_token=qq_form_token&expires_in=7776000&refresh_token=rf_1");

        HttpResponse<String> meResp = mock(HttpResponse.class);
        when(meResp.statusCode()).thenReturn(200);
        when(meResp.body()).thenReturn(
                "callback( {\"client_id\":\"102030405\",\"openid\":\"OPENID_999\",\"unionid\":\"UID_777\"} );");

        HttpResponse<String> infoResp = mock(HttpResponse.class);
        when(infoResp.statusCode()).thenReturn(200);
        when(infoResp.body()).thenReturn("""
                {
                  "ret": 0,
                  "nickname": "Epsilon 用户",
                  "figureurl_qq_1": "https://thirdqq.qlogo.cn/g?b=oidb&k=onlysmall&s=40"
                }
                """);

        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(tokenResp, meResp, infoResp);

        OAuthUserProfileDTO profile = strategy.fetchUserProfile("qq_code_2", strategy.redirectUri());

        assertThat(profile.getProviderUserId()).isEqualTo("OPENID_999");
        assertThat(profile.getUnionId()).isEqualTo("UID_777");
        assertThat(profile.getProviderAvatar()).isEqualTo("https://thirdqq.qlogo.cn/g?b=oidb&k=onlysmall&s=40");
        assertThat(profile.getRawProfile()).containsEntry("unionid", "UID_777");

        ArgumentCaptor<HttpRequest> reqCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient, times(3)).send(reqCaptor.capture(), any());
        assertThat(reqCaptor.getAllValues().get(1).uri().toString()).contains("unionid=1");
    }

    @SuppressWarnings("unchecked")
    @Test
    void rejectsNonZeroRetFromQqUserInfoApi() throws Exception {
        HttpResponse<String> tokenResp = mock(HttpResponse.class);
        when(tokenResp.statusCode()).thenReturn(200);
        when(tokenResp.body()).thenReturn("{\"access_token\":\"qq_token_err\"}");

        HttpResponse<String> meResp = mock(HttpResponse.class);
        when(meResp.statusCode()).thenReturn(200);
        when(meResp.body()).thenReturn("{\"client_id\":\"102030405\",\"openid\":\"OPENID_ERR\"}");

        HttpResponse<String> infoResp = mock(HttpResponse.class);
        when(infoResp.statusCode()).thenReturn(200);
        when(infoResp.body()).thenReturn("{\"ret\":-1,\"msg\":\"invalid openid\"}");

        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(tokenResp, meResp, infoResp);

        assertThatThrownBy(() -> strategy.fetchUserProfile("qq_code_err", strategy.redirectUri()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.THIRD_PARTY_ERROR);
    }
}
