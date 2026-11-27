package com.mcc.webagent.auth;

import com.mcc.webagent.auth.impl.JwtServiceImpl;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.site.SiteUrlBuilder;
import com.mcc.webagent.site.entity.SiteDO;
import com.mcc.webagent.site.mapper.SiteMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import java.nio.file.Files;
import java.nio.file.Path;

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

    @TempDir
    Path tempDir;

    private JwtService jwtService;
    private ValueOperations<String, String> valueOps;
    private SiteUrlBuilder siteUrlBuilder;
    private SiteMapper siteMapper;
    private SiteAuthzController controller;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);

        WebAgentProperties props = new WebAgentProperties();
        props.getJwt().setSecret("unit-test-secret-key-at-least-32-bytes-long-123456");
        props.getJwt().setTtlSeconds(604800L);
        props.getJwt().setCookieName("access_token");
        props.getSite().setRootDir(tempDir.toString());

        JwtServiceImpl impl = new JwtServiceImpl(props.getJwt(), redis);
        impl.init();
        jwtService = impl;
        siteUrlBuilder = new SiteUrlBuilder(props);
        siteMapper = mock(SiteMapper.class);
        controller = new SiteAuthzController(jwtService, siteUrlBuilder, siteMapper);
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

    @Test
    void allowsPublicAccessToPublishedLiveSiteAndPublishedPreviewVersionWhileKeepingDraftsPrivate() throws Exception {
        Path siteDir = siteUrlBuilder.siteDir(2L, 11L);
        Path v1Dir = Files.createDirectories(siteDir.resolve("v1"));
        Files.createDirectories(siteDir.resolve("v2"));
        Files.createDirectories(siteDir.resolve("v1-src"));

        // 优先用软链模拟 Linux 生产；若 Windows 环境无符号链接权限则自动降级为目录拷贝 + SiteMapper
        Path current = siteDir.resolve("current");
        boolean symlinkCreated = false;
        try {
            Files.createSymbolicLink(current, Path.of("v1"));
            symlinkCreated = true;
        } catch (UnsupportedOperationException | java.io.IOException ignored) {
            Files.createDirectories(current);
        }
        assertThat(Files.isDirectory(v1Dir)).isTrue();

        if (!symlinkCreated) {
            SiteDO published = new SiteDO();
            published.setId(11L);
            published.setUserId(2L);
            published.setCurrentVersion(1);
            when(siteMapper.selectById(11L)).thenReturn(published);
        }

        // 未登录访客可访问已发布线上站点与已发布版本的预演地址
        MockHttpServletRequest anonymousReq = new MockHttpServletRequest();
        assertThat(controller.authorize(anonymousReq, "/sites/2/11/").getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(controller.authorize(anonymousReq, "/sites/2/11/assets/app.js").getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(controller.authorize(anonymousReq, "/sites-preview/2/11/v1/").getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(controller.authorize(anonymousReq, "/sites-preview/2/11/v1/assets/app.js").getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        // 其他已登录用户同样可访问已发布站点，但不能访问未发布的 v2 草稿与源码目录
        JwtService.IssuedToken otherUser = jwtService.issueToken(9L, "visitor");
        when(valueOps.get("auth:session:" + otherUser.jti())).thenReturn("9");
        MockHttpServletRequest otherUserReq = new MockHttpServletRequest();
        otherUserReq.setCookies(new Cookie("access_token", otherUser.token()));

        assertThat(controller.authorize(otherUserReq, "/sites/2/11/").getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(controller.authorize(otherUserReq, "/sites-preview/2/11/v1/").getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(controller.authorize(otherUserReq, "/sites-preview/2/11/v2/").getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(controller.authorize(anonymousReq, "/sites-preview/2/11/v2/").getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(controller.authorize(anonymousReq, "/sites-preview/2/11/v1-src/package.json").getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        // 归属本人依然可以预览未发布的 v2 草稿
        JwtService.IssuedToken owner = jwtService.issueToken(2L, "owner");
        when(valueOps.get("auth:session:" + owner.jti())).thenReturn("2");
        MockHttpServletRequest ownerReq = new MockHttpServletRequest();
        ownerReq.setCookies(new Cookie("access_token", owner.token()));
        assertThat(controller.authorize(ownerReq, "/sites-preview/2/11/v2/").getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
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
