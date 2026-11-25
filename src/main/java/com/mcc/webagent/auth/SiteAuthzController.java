package com.mcc.webagent.auth;

import com.mcc.webagent.common.constant.HttpHeaderConsts;
import com.mcc.webagent.common.constant.SiteConsts;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Nginx {@code auth_request /_authz} 内部鉴权子请求接口。
 * 仅校验 Cookie 中的 JWT 签名与 Redis 活跃会话（零数据库查询、零本地缓存），
 * 并核对当前登录用户 ID 与静态路径中的用户 ID 完全一致；放行返回 204，拒绝返回 401。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@RestController
public class SiteAuthzController {

    private static final Pattern LIVE_SITE_URI = Pattern.compile("^/sites/([0-9]+)/([0-9]+)(/.*)?$");
    private static final Pattern PREVIEW_SITE_URI = Pattern.compile("^/sites-preview/([0-9]+)/([0-9]+)/v([0-9]+)(/.*)?$");

    private final JwtService jwtService;

    public SiteAuthzController(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    /**
     * 响应 Nginx 子请求鉴权：校验 Cookie 令牌并核验路径归属。
     */
    @GetMapping("/internal/site-authz")
    public ResponseEntity<Void> authorize(
            HttpServletRequest request,
            @RequestHeader(value = HttpHeaderConsts.X_ORIGINAL_URI, required = false) String originalUri) {

        Optional<Long> pathUserIdOpt = extractAuthorizedPathUserId(originalUri);
        if (pathUserIdOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        String cookieToken = JwtAuthenticationFilter.extractCookieToken(request, jwtService.getCookieName());
        if (cookieToken == null || cookieToken.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        Optional<AuthenticatedUser> userOpt = jwtService.verifyAndLoadSession(cookieToken);
        if (userOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        if (!Objects.equals(pathUserIdOpt.get(), userOpt.get().id())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        return ResponseEntity.noContent().build();
    }

    /**
     * 从站点或预演路径中严格解析并校验归属用户 ID，拦截路径穿越与源码目录访问。
     *
     * @param originalUri {@code X-Original-URI} 请求头值
     * @return 合法且安全的正整数用户 ID，否则返回空
     */
    public static Optional<Long> extractAuthorizedPathUserId(String originalUri) {
        if (originalUri == null || originalUri.isBlank()) {
            return Optional.empty();
        }

        String path = stripQueryAndFragment(originalUri);
        if (containsUnsafeSequence(path)) {
            return Optional.empty();
        }

        Matcher live = LIVE_SITE_URI.matcher(path);
        if (live.matches()) {
            return parsePositiveLong(live.group(1));
        }

        Matcher preview = PREVIEW_SITE_URI.matcher(path);
        if (preview.matches()) {
            return parsePositiveLong(preview.group(1));
        }

        return Optional.empty();
    }

    /**
     * 剥离 URI 中的查询字符串与锚点片段。
     */
    private static String stripQueryAndFragment(String uri) {
        String path = uri;
        int qIdx = path.indexOf('?');
        if (qIdx >= 0) {
            path = path.substring(0, qIdx);
        }
        int hashIdx = path.indexOf('#');
        if (hashIdx >= 0) {
            path = path.substring(0, hashIdx);
        }
        return path;
    }

    /**
     * 检查路径中是否包含路径穿越字符、编码绕过或受保护的源码目录后缀。
     */
    private static boolean containsUnsafeSequence(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return path.contains("..")
                || path.contains("\\")
                || path.contains("//")
                || path.indexOf('\0') >= 0
                || lower.contains("%2e")
                || lower.contains("%2f")
                || lower.contains("%5c")
                || lower.contains("%00")
                || lower.contains(SiteConsts.SRC_DIR_SUFFIX);
    }

    private static Optional<Long> parsePositiveLong(String digits) {
        try {
            long val = Long.parseLong(digits);
            return val > 0L ? Optional.of(val) : Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
