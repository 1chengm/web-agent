package com.mcc.webagent.site;

import com.mcc.webagent.auth.AuthenticatedUser;
import com.mcc.webagent.auth.JwtAuthenticationFilter;
import com.mcc.webagent.auth.JwtService;
import com.mcc.webagent.auth.SiteAuthzController;
import com.mcc.webagent.common.constant.HttpHeaderConsts;
import com.mcc.webagent.common.constant.SiteConsts;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Windows 本地开发态静态站点托管兜底控制器（镜像 {@code docs/nginx-sites.conf} 行为）。
 * 生产环境默认关闭，仅在 {@code webagent.site.dev-static-serving=true} 时启用。
 *
 * @author mcc
 * @since 2026-11-24
 */
@RestController
@ConditionalOnProperty(name = "webagent.site.dev-static-serving", havingValue = "true")
public class DevStaticSiteController {

    private static final Pattern LIVE_NO_SLASH = Pattern.compile("^/sites/([0-9]+)/([0-9]+)$");
    private static final Pattern LIVE_PATH = Pattern.compile("^/sites/([0-9]+)/([0-9]+)(/.*)$");
    private static final Pattern PREVIEW_NO_SLASH = Pattern.compile("^/sites-preview/([0-9]+)/([0-9]+)/v([0-9]+)$");
    private static final Pattern PREVIEW_PATH = Pattern.compile("^/sites-preview/([0-9]+)/([0-9]+)/v([0-9]+)(/.*)$");

    private final JwtService jwtService;
    private final SiteUrlBuilder urlBuilder;

    public DevStaticSiteController(JwtService jwtService, SiteUrlBuilder urlBuilder) {
        this.jwtService = jwtService;
        this.urlBuilder = urlBuilder;
    }

    @GetMapping({"/sites/**", "/sites-preview/**"})
    public ResponseEntity<Resource> serveStatic(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (LIVE_NO_SLASH.matcher(uri).matches() || PREVIEW_NO_SLASH.matcher(uri).matches()) {
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.LOCATION, uri + "/")
                    .build();
        }

        Optional<Long> authorizedUserId = SiteAuthzController.extractAuthorizedPathUserId(uri);
        if (authorizedUserId.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        String cookieToken = JwtAuthenticationFilter.extractCookieToken(request, jwtService.getCookieName());
        Optional<AuthenticatedUser> currentUser = jwtService.verifyAndLoadSession(cookieToken);
        if (currentUser.isEmpty() || !Objects.equals(authorizedUserId.get(), currentUser.get().id())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        return resolveAndServeFile(uri);
    }

    private ResponseEntity<Resource> resolveAndServeFile(String uri) {
        Path rootDir;
        String subPath;
        Matcher liveMatcher = LIVE_PATH.matcher(uri);
        Matcher previewMatcher = PREVIEW_PATH.matcher(uri);
        if (liveMatcher.matches()) {
            long uid = Long.parseLong(liveMatcher.group(1));
            long siteId = Long.parseLong(liveMatcher.group(2));
            rootDir = urlBuilder.siteDir(uid, siteId).resolve(SiteConsts.CURRENT_LINK_NAME);
            subPath = liveMatcher.group(3);
        } else if (previewMatcher.matches()) {
            long uid = Long.parseLong(previewMatcher.group(1));
            long siteId = Long.parseLong(previewMatcher.group(2));
            int version = Integer.parseInt(previewMatcher.group(3));
            rootDir = urlBuilder.versionDistDir(uid, siteId, version);
            subPath = previewMatcher.group(4);
        } else {
            return ResponseEntity.notFound().build();
        }

        if (!Files.isDirectory(rootDir)) {
            return ResponseEntity.notFound().build();
        }

        boolean isHtmlEntry = "/".equals(subPath) || subPath.endsWith(".html");
        String rel = "/".equals(subPath) ? SiteConsts.INDEX_HTML : subPath.substring(1);

        try {
            Path canonicalRoot = rootDir.toRealPath();
            Path resolved = canonicalRoot.resolve(rel).normalize();
            if (!resolved.startsWith(canonicalRoot)) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }
            if (!Files.isRegularFile(resolved) && isHtmlEntry) {
                resolved = canonicalRoot.resolve(SiteConsts.INDEX_HTML);
            }
            if (!Files.isRegularFile(resolved)) {
                return ResponseEntity.notFound().build();
            }
            Path realFile = resolved.toRealPath();
            if (!realFile.startsWith(canonicalRoot)) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }

            MediaType mediaType = MediaTypeFactory.getMediaType(realFile.getFileName().toString())
                    .orElse(MediaType.APPLICATION_OCTET_STREAM);
            String cacheControl = isHtmlEntry
                    ? HttpHeaderConsts.NO_CACHE_HEADER_VALUE
                    : HttpHeaderConsts.IMMUTABLE_CACHE_HEADER_VALUE;

            Resource body = isHtmlEntry
                    ? buildHtmlResourceWithAnchorShim(realFile)
                    : new FileSystemResource(realFile);

            return ResponseEntity.ok()
                    .contentType(mediaType)
                    .header(HttpHeaders.CACHE_CONTROL, cacheControl)
                    .header(HttpHeaderConsts.CONTENT_SECURITY_POLICY, SiteConsts.BASELINE_CSP_HEADER)
                    .body(body);
        } catch (IOException e) {
            return ResponseEntity.notFound().build();
        }
    }

    /**
     * 为入口 HTML 注入单页锚点与 Hash 路由兼容脚本，保持本地开发态与生产 Nginx {@code sub_filter} 行为一致。
     *
     * @param htmlFile HTML 文件真实路径
     * @return 注入后的字节资源
     * @throws IOException 读取文件失败时抛出
     */
    static Resource buildHtmlResourceWithAnchorShim(Path htmlFile) throws IOException {
        String html = Files.readString(htmlFile, StandardCharsets.UTF_8);
        String patched = injectAnchorShimIfNeeded(html);
        return new ByteArrayResource(patched.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 若 HTML 尚未包含锚点兼容脚本且存在 {@code </head>}，则在 {@code </head>} 前注入兼容脚本。
     *
     * @param html 原始 HTML 文本
     * @return 注入后的 HTML 文本
     */
    static String injectAnchorShimIfNeeded(String html) {
        if (html == null || html.contains(SiteConsts.ANCHOR_SHIM_MARKER)) {
            return html == null ? "" : html;
        }
        int headCloseIdx = html.indexOf(SiteConsts.HTML_HEAD_CLOSE_TAG);
        if (headCloseIdx < 0) {
            return html;
        }
        return html.substring(0, headCloseIdx)
                + SiteConsts.ANCHOR_NAVIGATION_SHIM_HTML
                + html.substring(headCloseIdx);
    }
}
