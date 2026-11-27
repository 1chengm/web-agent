package com.mcc.webagent.auth;

import com.mcc.webagent.common.constant.HttpHeaderConsts;
import com.mcc.webagent.common.constant.SiteConsts;
import com.mcc.webagent.site.SiteUrlBuilder;
import com.mcc.webagent.site.entity.SiteDO;
import com.mcc.webagent.site.mapper.SiteMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Nginx {@code auth_request /_authz} 内部鉴权子请求接口。
 * <ul>
 *   <li>已发布的线上站点（{@code /sites/{uid}/{siteId}/}）以及指向当前线上版本的预演地址
 *       （{@code /sites-preview/{uid}/{siteId}/v{n}/}）允许公开访问；</li>
 *   <li>未发布站点与未发布草稿版本仅校验 Cookie 中的 JWT 签名与 Redis 活跃会话，
 *       核对当前登录用户 ID 与静态路径中的用户 ID 完全一致后放行（204），否则拒绝（401）。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-11-24
 */
@RestController
public class SiteAuthzController {

    private static final Pattern LIVE_SITE_URI = Pattern.compile("^/sites/([0-9]+)/([0-9]+)(/.*)?$");
    private static final Pattern PREVIEW_SITE_URI = Pattern.compile("^/sites-preview/([0-9]+)/([0-9]+)/v([0-9]+)(/.*)?$");

    private final JwtService jwtService;
    private final SiteUrlBuilder siteUrlBuilder;
    private final SiteMapper siteMapper;

    @Autowired
    public SiteAuthzController(
            JwtService jwtService,
            SiteUrlBuilder siteUrlBuilder,
            ObjectProvider<SiteMapper> siteMapperProvider) {
        this(jwtService, siteUrlBuilder, siteMapperProvider.getIfAvailable());
    }

    public SiteAuthzController(JwtService jwtService, SiteUrlBuilder siteUrlBuilder, SiteMapper siteMapper) {
        this.jwtService = jwtService;
        this.siteUrlBuilder = siteUrlBuilder;
        this.siteMapper = siteMapper;
    }

    /**
     * 响应 Nginx 子请求鉴权：已发布站点公开访问，未发布草稿仅归属用户本人可访问。
     *
     * @param request     HTTP 请求
     * @param originalUri Nginx 透传的原始请求路径（{@code X-Original-URI}）
     * @return 放行返回 204，拒绝返回 401
     */
    @GetMapping("/internal/site-authz")
    public ResponseEntity<Void> authorize(
            HttpServletRequest request,
            @RequestHeader(value = HttpHeaderConsts.X_ORIGINAL_URI, required = false) String originalUri) {
        if (!isAuthorized(request, originalUri)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.noContent().build();
    }

    /**
     * 校验当前请求是否有权访问目标站点静态资源（供 Nginx 子请求与本地开发态静态托管复用）。
     *
     * @param request     HTTP 请求
     * @param originalUri 原始请求 URI
     * @return {@code true} 表示放行，{@code false} 表示拒绝
     */
    public boolean isAuthorized(HttpServletRequest request, String originalUri) {
        Optional<SiteAccessTarget> targetOpt = parseAccessTarget(originalUri);
        if (targetOpt.isEmpty()) {
            return false;
        }
        SiteAccessTarget target = targetOpt.get();
        if (isPubliclyPublishedTarget(target)) {
            return true;
        }
        return isOwnerAuthenticated(request, target.userId());
    }

    /**
     * 从站点或预演路径中严格解析并校验归属用户 ID，拦截路径穿越与源码目录访问。
     *
     * @param originalUri {@code X-Original-URI} 请求头值
     * @return 合法且安全的正整数用户 ID，否则返回空
     */
    public static Optional<Long> extractAuthorizedPathUserId(String originalUri) {
        return parseAccessTarget(originalUri).map(SiteAccessTarget::userId);
    }

    /**
     * 解析并安全校验静态站点访问目标（线上站点或指定版本预演站点）。
     *
     * @param originalUri 原始请求 URI
     * @return 合法访问目标，非法或存在越权序列时返回空
     */
    static Optional<SiteAccessTarget> parseAccessTarget(String originalUri) {
        if (originalUri == null || originalUri.isBlank()) {
            return Optional.empty();
        }

        String path = stripQueryAndFragment(originalUri);
        if (containsUnsafeSequence(path)) {
            return Optional.empty();
        }

        Matcher live = LIVE_SITE_URI.matcher(path);
        if (live.matches()) {
            Optional<Long> uid = parsePositiveLong(live.group(1));
            Optional<Long> siteId = parsePositiveLong(live.group(2));
            if (uid.isPresent() && siteId.isPresent()) {
                return Optional.of(new SiteAccessTarget(true, uid.get(), siteId.get(), null));
            }
            return Optional.empty();
        }

        Matcher preview = PREVIEW_SITE_URI.matcher(path);
        if (preview.matches()) {
            Optional<Long> uid = parsePositiveLong(preview.group(1));
            Optional<Long> siteId = parsePositiveLong(preview.group(2));
            Optional<Integer> version = parsePositiveInt(preview.group(3));
            if (uid.isPresent() && siteId.isPresent() && version.isPresent()) {
                return Optional.of(new SiteAccessTarget(false, uid.get(), siteId.get(), version.get()));
            }
            return Optional.empty();
        }

        return Optional.empty();
    }

    /**
     * 判断目标路径是否属于已正式发布并对外公开的站点资源。
     * <p>
     * 生产 Linux 环境优先通过本地 {@code current} 软链判定（零数据库查询）；
     * Windows 本地开发态目录拷贝策略下回退核对数据库中的 {@code currentVersion}。
     */
    private boolean isPubliclyPublishedTarget(SiteAccessTarget target) {
        if (siteUrlBuilder == null) {
            return false;
        }
        Path currentPath = siteUrlBuilder.siteDir(target.userId(), target.siteId())
                .resolve(SiteConsts.CURRENT_LINK_NAME);
        if (!Files.isDirectory(currentPath)) {
            return false;
        }
        if (target.live()) {
            return true;
        }
        return isPublishedVersionMatch(currentPath, target);
    }

    private boolean isPublishedVersionMatch(Path currentPath, SiteAccessTarget target) {
        String expectedVersionDir = SiteConsts.VERSION_PREFIX + target.version();
        if (Files.isSymbolicLink(currentPath)) {
            try {
                Path linkTarget = Files.readSymbolicLink(currentPath);
                Path fileName = linkTarget.getFileName();
                return fileName != null && expectedVersionDir.equals(fileName.toString());
            } catch (IOException e) {
                return false;
            }
        }
        if (siteMapper == null) {
            return false;
        }
        SiteDO siteDO = siteMapper.selectById(target.siteId());
        return siteDO != null
                && Objects.equals(siteDO.getUserId(), target.userId())
                && Objects.equals(siteDO.getCurrentVersion(), target.version());
    }

    private boolean isOwnerAuthenticated(HttpServletRequest request, long pathUserId) {
        String cookieToken = JwtAuthenticationFilter.extractCookieToken(request, jwtService.getCookieName());
        if (cookieToken == null || cookieToken.isBlank()) {
            return false;
        }
        Optional<AuthenticatedUser> userOpt = jwtService.verifyAndLoadSession(cookieToken);
        return userOpt.isPresent() && Objects.equals(pathUserId, userOpt.get().id());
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

    private static Optional<Integer> parsePositiveInt(String digits) {
        try {
            int val = Integer.parseInt(digits);
            return val > 0 ? Optional.of(val) : Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /**
     * 站点静态资源访问目标值对象。
     *
     * @param live    {@code true} 表示正式发布路径 {@code /sites/}，{@code false} 表示预演路径 {@code /sites-preview/}
     * @param userId  归属用户 ID
     * @param siteId  站点 ID
     * @param version 预演版本号（仅预演路径非空）
     */
    record SiteAccessTarget(boolean live, long userId, long siteId, Integer version) {
    }
}
