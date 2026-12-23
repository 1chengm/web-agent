package com.mcc.webagent.config;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.model.po.UserPO;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

/**
 * {@link AuthTokenInterceptor} 拦截鉴权、上下文绑定清理及 OPTIONS/ASYNC 放行单元测试。
 *
 * @author web-agent
 * @since 2026-11-27
 */
class AuthTokenInterceptorTest {

    private JwtUtils jwtUtils;
    private UserAccountManager userAccountManager;
    private AuthTokenInterceptor interceptor;

    @BeforeEach
    void setUp() {
        WebAgentProperties props = new WebAgentProperties();
        props.getJwt().setSecret("interceptor-test-secret-key-at-least-32-bytes-long");
        props.getJwt().setTtlSeconds(3600L);
        props.getJwt().setCookieName("access_token");
        jwtUtils = new JwtUtils(props);
        jwtUtils.init();
        userAccountManager = Mockito.mock(UserAccountManager.class);
        when(userAccountManager.findActiveUserById(anyLong())).thenAnswer(inv -> {
            UserPO u = new UserPO();
            u.setId(inv.getArgument(0));
            u.setStatus((short) 1);
            return u;
        });
        interceptor = new AuthTokenInterceptor(jwtUtils, userAccountManager);
    }

    @AfterEach
    void tearDown() {
        UserContextUtils.clear();
    }

    @Test
    void setsUserContextOnValidBearerOrCookieAndClearsOnAfterCompletion() {
        String token = jwtUtils.generateToken(88L);

        MockHttpServletRequest bearerReq = new MockHttpServletRequest("GET", "/api/users/profile");
        bearerReq.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        MockHttpServletResponse res = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(bearerReq, res, new Object())).isTrue();
        assertThat(UserContextUtils.getUserId()).isEqualTo(88L);
        assertThat(UserContextUtils.requireUserId()).isEqualTo(88L);

        interceptor.afterCompletion(bearerReq, res, new Object(), null);
        assertThat(UserContextUtils.getUserId()).isNull();

        MockHttpServletRequest cookieReq = new MockHttpServletRequest("GET", "/api/users/profile");
        cookieReq.setCookies(new Cookie("access_token", token));
        assertThat(interceptor.preHandle(cookieReq, res, new Object())).isTrue();
        assertThat(UserContextUtils.getUserId()).isEqualTo(88L);

        interceptor.afterCompletion(cookieReq, res, new Object(), new RuntimeException("boom"));
        assertThat(UserContextUtils.getUserId()).isNull();
    }

    @Test
    void throwsUnauthorizedWhenTokenMissingOrInvalid() {
        MockHttpServletRequest missingReq = new MockHttpServletRequest("GET", "/api/chat/conversations");
        MockHttpServletResponse res = new MockHttpServletResponse();

        assertThatThrownBy(() -> interceptor.preHandle(missingReq, res, new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.UNAUTHORIZED);
        assertThat(UserContextUtils.getUserId()).isNull();

        MockHttpServletRequest badReq = new MockHttpServletRequest("GET", "/api/chat/conversations");
        badReq.addHeader(HttpHeaders.AUTHORIZATION, "Bearer invalid.jwt.token");
        assertThatThrownBy(() -> interceptor.preHandle(badReq, res, new Object()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.UNAUTHORIZED);

        assertThatThrownBy(UserContextUtils::requireUserId)
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.UNAUTHORIZED);
    }

    @Test
    void bypassesOptionsAndAsyncDispatchesWithoutToken() {
        MockHttpServletResponse res = new MockHttpServletResponse();

        MockHttpServletRequest optionsReq = new MockHttpServletRequest("OPTIONS", "/api/chat/turns");
        assertThat(interceptor.preHandle(optionsReq, res, new Object())).isTrue();
        assertThat(UserContextUtils.getUserId()).isNull();

        MockHttpServletRequest asyncReq = new MockHttpServletRequest("GET", "/api/chat/turns/1/events");
        asyncReq.setDispatcherType(DispatcherType.ASYNC);
        assertThat(interceptor.preHandle(asyncReq, res, new Object())).isTrue();
        assertThat(UserContextUtils.getUserId()).isNull();
    }
}
