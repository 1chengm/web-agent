package com.mcc.webagent.common.util;

import com.mcc.webagent.config.WebAgentProperties;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.mock.web.MockHttpServletRequest;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link JwtUtils} 纯无状态令牌签发、验签解析、过期/篡改拒绝与抽取优先级单元测试。
 *
 * @author web-agent
 * @since 2026-11-27
 */
class JwtUtilsTest {

    private static final String TEST_SECRET = "unit-test-stateless-jwt-secret-key-at-least-32-bytes";

    private JwtUtils jwtUtils;

    @BeforeEach
    void setUp() {
        WebAgentProperties props = new WebAgentProperties();
        props.getJwt().setSecret(TEST_SECRET);
        props.getJwt().setTtlSeconds(3600L);
        props.getJwt().setCookieName("access_token");
        jwtUtils = new JwtUtils(props);
        jwtUtils.init();
    }

    @Test
    void generatesAndParsesValidToken() {
        String token = jwtUtils.generateToken(101L);

        assertThat(token).isNotBlank();
        assertThat(jwtUtils.parseUserId(token)).contains(101L);
        var claims = Jwts.parser()
                .verifyWith(Keys.hmacShaKeyFor(TEST_SECRET.getBytes(StandardCharsets.UTF_8)))
                .build()
                .parseSignedClaims(token)
                .getPayload();
        assertThat(claims.getSubject()).isEqualTo("101");
        assertThat(claims.getId()).isNotBlank();
        assertThat(claims.containsKey("username")).isFalse();
    }

    @Test
    void rejectsExpiredTamperedAndMalformedTokens() {
        String expired = Jwts.builder()
                .id("jti-expired")
                .subject("101")
                .issuedAt(Date.from(Instant.now().minusSeconds(120)))
                .expiration(Date.from(Instant.now().minusSeconds(60)))
                .signWith(Keys.hmacShaKeyFor(TEST_SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256)
                .compact();
        assertThat(jwtUtils.parseUserId(expired)).isEmpty();

        String valid = jwtUtils.generateToken(101L);
        String[] parts = valid.split("\\.");
        String sig = parts[2];
        int mid = sig.length() / 2;
        char flipped = sig.charAt(mid) == 'A' ? 'B' : 'A';
        String tampered = parts[0] + "." + parts[1] + "." + sig.substring(0, mid) + flipped + sig.substring(mid + 1);
        assertThat(jwtUtils.parseUserId(tampered)).isEmpty();

        assertThat(jwtUtils.parseUserId(null)).isEmpty();
        assertThat(jwtUtils.parseUserId("   ")).isEmpty();
        assertThat(jwtUtils.parseUserId("not.a.jwt")).isEmpty();
    }

    @Test
    void supportsShortSecretDerivationAndBlankFallbackSecret() {
        WebAgentProperties shortSecretProps = new WebAgentProperties();
        shortSecretProps.getJwt().setSecret("short");
        JwtUtils shortUtils = new JwtUtils(shortSecretProps);
        String shortToken = shortUtils.generateToken(7L);
        assertThat(shortUtils.parseUserId(shortToken)).contains(7L);

        WebAgentProperties blankProps = new WebAgentProperties();
        blankProps.getJwt().setSecret("");
        JwtUtils fallbackUtils = new JwtUtils(blankProps);
        String fallbackToken = fallbackUtils.generateToken(9L);
        assertThat(fallbackUtils.parseUserId(fallbackToken)).contains(9L);
    }

    @Test
    void extractsBearerTokenBeforeCookieAndBuildsCookies() {
        MockHttpServletRequest bothReq = new MockHttpServletRequest();
        bothReq.addHeader(HttpHeaders.AUTHORIZATION, "Bearer bearer-jwt-token");
        bothReq.setCookies(new Cookie("access_token", "cookie-jwt-token"));
        assertThat(jwtUtils.extractToken(bothReq)).isEqualTo("bearer-jwt-token");
        assertThat(jwtUtils.extractCookieToken(bothReq)).isEqualTo("cookie-jwt-token");

        MockHttpServletRequest cookieOnlyReq = new MockHttpServletRequest();
        cookieOnlyReq.setCookies(new Cookie("access_token", "cookie-only-token"));
        assertThat(jwtUtils.extractToken(cookieOnlyReq)).isEqualTo("cookie-only-token");

        ResponseCookie authCookie = jwtUtils.buildAuthCookie("tok-123");
        assertThat(authCookie.getName()).isEqualTo("access_token");
        assertThat(authCookie.getValue()).isEqualTo("tok-123");
        assertThat(authCookie.isHttpOnly()).isTrue();
        assertThat(authCookie.getSameSite()).isEqualTo("Lax");
        assertThat(authCookie.getMaxAge().getSeconds()).isEqualTo(3600L);

        ResponseCookie clearCookie = jwtUtils.buildClearCookie();
        assertThat(clearCookie.getValue()).isEmpty();
        assertThat(clearCookie.getMaxAge().getSeconds()).isZero();
    }
}
