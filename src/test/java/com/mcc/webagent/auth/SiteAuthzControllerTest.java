package com.mcc.webagent.auth;

import com.mcc.webagent.auth.impl.JwtServiceImpl;
import com.mcc.webagent.config.WebAgentProperties;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link SiteAuthzController} 站点静态资源鉴权单元测试。
 *
 * @author web-agent
 * @since 2026-11-24
 */
class SiteAuthzControllerTest {

    private JwtService jwtService;
    private ValueOperations<String, String> valueOps;
    private SiteAuthzController controller;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);

        WebAgentProperties.Jwt jwtProps = new WebAgentProperties.Jwt();
        jwtProps.setSecret("unit-test-secret-key-at-least-32-bytes-long-123456");
        jwtProps.setTtlSeconds(604800L);
        jwtProps.setCookieName("access_token");

        JwtServiceImpl impl = new JwtServiceImpl(jwtProps, redis);
        impl.init();
        jwtService = impl;
        controller = new SiteAuthzController(jwtService);
    }

    @Test
    void authorizesOwnerAndBlocksCrossUserAndUnsafeUris() {
        JwtService.IssuedToken issued = jwtService.issueToken(1L, "alice");
        when(valueOps.get("auth:session:" + issued.jti())).thenReturn("1");

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setCookies(new Cookie("access_token", issued.token()));

        // 本人访问线上站点与预演站点均应放行返回 204
        assertThat(controller.authorize(req, "/sites/1/15/").getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(controller.authorize(req, "/sites-preview/1/15/v2/assets/app.js").getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        // 跨用户访问及前缀伪造（uid 1 尝试访问 uid 10）应返回 401 且不得 302 重定向
        ResponseEntity<Void> cross = controller.authorize(req, "/sites/2/15/");
        assertThat(cross.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(cross.getHeaders().getLocation()).isNull();

        assertThat(controller.authorize(req, "/sites/10/1/").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(controller.authorize(req, "/sites-preview/2/1/v1/").getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        // 路径穿越、非法格式、非数字 ID、-src 源码目录、缺少请求头均应拦截返回 401
        assertThat(controller.authorize(req, null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(controller.authorize(req, "/api/sites").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(controller.authorize(req, "/sites/../1/1/").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(controller.authorize(req, "/sites/1/abc/").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(controller.authorize(req, "/sites-preview/1/15/v1-src/package.json").getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(controller.authorize(req, "/sites/1/15/%2e%2e/secret").getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        // 会话已吊销时返回 401
        when(valueOps.get(anyString())).thenReturn(null);
        assertThat(controller.authorize(req, "/sites/1/15/").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void rejectsTamperedTokenAndMissingCookie() {
        JwtService.IssuedToken issued = jwtService.issueToken(7L, "bob");
        when(valueOps.get(any())).thenReturn("7");

        String tampered = tamperSignature(issued.token());

        MockHttpServletRequest tamperedReq = new MockHttpServletRequest();
        tamperedReq.setCookies(new Cookie("access_token", tampered));
        assertThat(controller.authorize(tamperedReq, "/sites/7/1/").getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        MockHttpServletRequest noCookieReq = new MockHttpServletRequest();
        assertThat(controller.authorize(noCookieReq, "/sites/7/1/").getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    /**
     * 篡改 JWT 签名段中间的字符：base64url 末位字符可能解码出相同字节，
     * 直接改末位会导致测试偶发通过，因此固定修改签名段中部字符。
     */
    private static String tamperSignature(String token) {
        String[] parts = token.split("\\.");
        String signature = parts[2];
        int index = signature.length() / 2;
        char original = signature.charAt(index);
        char replacement = original == 'A' ? 'B' : 'A';
        parts[2] = signature.substring(0, index) + replacement + signature.substring(index + 1);
        return String.join(".", parts);
    }
}
