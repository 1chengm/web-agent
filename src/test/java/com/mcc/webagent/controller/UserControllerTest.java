package com.mcc.webagent.controller;

import com.mcc.webagent.common.result.Result;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.param.OAuthCallbackParam;
import com.mcc.webagent.model.request.EmailCodeLoginRequest;
import com.mcc.webagent.model.request.EmailRegisterRequest;
import com.mcc.webagent.model.request.OAuthCallbackRequest;
import com.mcc.webagent.model.request.PasswordLoginRequest;
import com.mcc.webagent.model.request.SendEmailCodeRequest;
import com.mcc.webagent.model.vo.AuthVO;
import com.mcc.webagent.model.vo.EmailCodeSendVO;
import com.mcc.webagent.model.vo.OAuthCallbackVO;
import com.mcc.webagent.model.vo.UserVO;
import com.mcc.webagent.service.OAuthService;
import com.mcc.webagent.service.UserMemoryService;
import com.mcc.webagent.service.UserService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link UserController} 路由绑定、真实 IP 传递与 Cookie 下发策略（仅 LOGIN 下发、BIND 不覆盖）单元测试。
 *
 * @author web-agent
 * @since 2026-12-04
 */
class UserControllerTest {

    private UserService userService;
    private OAuthService oauthService;
    private UserMemoryService userMemoryService;
    private com.mcc.webagent.service.UserUsageService userUsageService;
    private JwtUtils jwtUtils;
    private UserController controller;

    @BeforeEach
    void setUp() {
        WebAgentProperties props = new WebAgentProperties();
        props.getJwt().setSecret("controller-unit-test-secret-key-at-least-32-bytes");
        props.getJwt().setTtlSeconds(3600L);
        props.getJwt().setCookieName("access_token");
        jwtUtils = new JwtUtils(props);
        jwtUtils.init();

        userService = mock(UserService.class);
        oauthService = mock(OAuthService.class);
        userMemoryService = mock(UserMemoryService.class);
        userUsageService = mock(com.mcc.webagent.service.UserUsageService.class);
        controller = new UserController(userService, oauthService, userMemoryService, userUsageService, jwtUtils);
    }

    @AfterEach
    void tearDown() {
        UserContextUtils.clear();
    }

    @Test
    void setsAuthCookieOnRegisterPasswordLoginAndEmailCodeLoginAndClearsOnLogout() {
        UserVO user = UserVO.builder().id(1L).email("alice@example.com").nickname("Alice").roles(List.of("USER")).build();
        AuthVO auth = new AuthVO("jwt-token-1", user);

        when(userService.register(any(EmailRegisterRequest.class))).thenReturn(auth);
        MockHttpServletResponse regRes = new MockHttpServletResponse();
        Result<AuthVO> regResult = controller.register(new EmailRegisterRequest(), regRes);
        assertThat(regResult.isSuccess()).isTrue();
        assertThat(regRes.getHeader(HttpHeaders.SET_COOKIE)).contains("access_token=jwt-token-1");

        when(userService.login(any(PasswordLoginRequest.class))).thenReturn(auth);
        MockHttpServletResponse loginRes = new MockHttpServletResponse();
        controller.login(new PasswordLoginRequest(), loginRes);
        assertThat(loginRes.getHeader(HttpHeaders.SET_COOKIE)).contains("access_token=jwt-token-1");

        when(userService.loginByEmailCode(any(EmailCodeLoginRequest.class))).thenReturn(auth);
        MockHttpServletResponse codeLoginRes = new MockHttpServletResponse();
        controller.loginByEmailCode(new EmailCodeLoginRequest(), codeLoginRes);
        assertThat(codeLoginRes.getHeader(HttpHeaders.SET_COOKIE)).contains("access_token=jwt-token-1");

        MockHttpServletResponse logoutRes = new MockHttpServletResponse();
        controller.logout(logoutRes);
        assertThat(logoutRes.getHeader(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");
    }

    @Test
    void oauthCallbackSetsCookieOnlyOnLoginAndNeverOnBind() {
        UserVO user = UserVO.builder().id(10L).email("alice@example.com").nickname("Alice").build();
        AuthVO auth = new AuthVO("oauth-jwt-10", user);

        // LOGIN 模式 -> 下发 Set-Cookie
        when(oauthService.handleCallback(any(OAuthCallbackParam.class)))
                .thenReturn(new OAuthCallbackVO("LOGIN", "/", auth, user));
        MockHttpServletRequest loginReq = new MockHttpServletRequest();
        MockHttpServletResponse loginRes = new MockHttpServletResponse();
        Result<OAuthCallbackVO> loginResult = controller.oauthCallback("github", new OAuthCallbackRequest(), loginReq, loginRes);
        assertThat(loginResult.getData().getAction()).isEqualTo("LOGIN");
        assertThat(loginRes.getHeader(HttpHeaders.SET_COOKIE)).contains("access_token=oauth-jwt-10");
        verify(oauthService).handleCallback(new OAuthCallbackParam("github", null, null, null));

        // BIND 模式 -> 传入从当前请求提取的 currentUserId，且绝对不下发 Set-Cookie
        String existingJwt = jwtUtils.generateToken(10L);
        when(oauthService.handleCallback(new OAuthCallbackParam("github", null, null, 10L)))
                .thenReturn(new OAuthCallbackVO("BIND", "/", null, user));
        MockHttpServletRequest bindReq = new MockHttpServletRequest();
        bindReq.setCookies(new Cookie("access_token", existingJwt));
        MockHttpServletResponse bindRes = new MockHttpServletResponse();
        Result<OAuthCallbackVO> bindResult = controller.oauthCallback("github", new OAuthCallbackRequest(), bindReq, bindRes);
        assertThat(bindResult.getData().getAction()).isEqualTo("BIND");
        assertThat(bindResult.getData().getAuth()).isNull();
        assertThat(bindRes.getHeader(HttpHeaders.SET_COOKIE)).isNull();
    }

    @Test
    void sendEmailCodePassesExtractedClientIpToService() {
        when(userService.sendPublicEmailCode(any(SendEmailCodeRequest.class), eq("203.0.113.99")))
                .thenReturn(new EmailCodeSendVO(60, 300));
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr("127.0.0.1");
        req.addHeader("X-Forwarded-For", "203.0.113.99");

        Result<EmailCodeSendVO> res = controller.sendEmailCode(new SendEmailCodeRequest(), req);
        assertThat(res.getData().getCooldownSeconds()).isEqualTo(60);
        verify(userService).sendPublicEmailCode(any(SendEmailCodeRequest.class), eq("203.0.113.99"));
    }
}
