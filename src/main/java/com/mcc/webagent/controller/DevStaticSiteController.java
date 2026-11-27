package com.mcc.webagent.controller;

import com.mcc.webagent.common.constant.HttpHeaderConstant;
import com.mcc.webagent.common.constant.SiteConstant;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.common.util.SitePathUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.param.SiteAccessParam;
import com.mcc.webagent.service.SiteService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
import java.nio.file.Files;
import java.nio.file.Path;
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
@RequiredArgsConstructor
@ConditionalOnProperty(name = "webagent.site.dev-static-serving", havingValue = "true")
public class DevStaticSiteController {

    private static final Pattern LIVE_NO_SLASH = Pattern.compile("^/sites/([0-9]+)/([0-9]+)$");
    private static final Pattern LIVE_PATH = Pattern.compile("^/sites/([0-9]+)/([0-9]+)(/.*)$");
    private static final Pattern PREVIEW_NO_SLASH = Pattern.compile("^/sites-preview/([0-9]+)/([0-9]+)/v([0-9]+)$");
    private static final Pattern PREVIEW_PATH = Pattern.compile("^/sites-preview/([0-9]+)/([0-9]+)/v([0-9]+)(/.*)$");

    private final SiteService siteService;
    private final JwtUtils jwtUtils;
    private final WebAgentProperties properties;

    @GetMapping({"/sites/**", "/sites-preview/**"})
    public ResponseEntity<Resource> serveStatic(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (LIVE_NO_SLASH.matcher(uri).matches() || PREVIEW_NO_SLASH.matcher(uri).matches()) {
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.LOCATION, uri + "/")
                    .build();
        }

        SiteAccessParam accessParam = new SiteAccessParam(uri, jwtUtils.extractCookieToken(request));
        if (!siteService.authorizeSiteAccess(accessParam)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        return resolveAndServeFile(uri);
    }

    private ResponseEntity<Resource> resolveAndServeFile(String uri) {
        Path rootDir;
        String subPath;
        Matcher liveMatcher = LIVE_PATH.matcher(uri);
        Matcher previewMatcher = PREVIEW_PATH.matcher(uri);
        WebAgentProperties.Site siteProps = properties.getSite();
        if (liveMatcher.matches()) {
            long uid = Long.parseLong(liveMatcher.group(1));
            long siteId = Long.parseLong(liveMatcher.group(2));
            rootDir = SitePathUtils.siteDir(siteProps, uid, siteId).resolve(SiteConstant.CURRENT_LINK_NAME);
            subPath = liveMatcher.group(3);
        } else if (previewMatcher.matches()) {
            long uid = Long.parseLong(previewMatcher.group(1));
            long siteId = Long.parseLong(previewMatcher.group(2));
            int version = Integer.parseInt(previewMatcher.group(3));
            rootDir = SitePathUtils.versionDistDir(siteProps, uid, siteId, version);
            subPath = previewMatcher.group(4);
        } else {
            return ResponseEntity.notFound().build();
        }

        if (!Files.isDirectory(rootDir)) {
            return ResponseEntity.notFound().build();
        }

        boolean isHtmlEntry = "/".equals(subPath) || subPath.endsWith(".html");
        String rel = "/".equals(subPath) ? SiteConstant.INDEX_HTML : subPath.substring(1);

        try {
            Path canonicalRoot = rootDir.toRealPath();
            Path resolved = canonicalRoot.resolve(rel).normalize();
            if (!resolved.startsWith(canonicalRoot)) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }
            if (!Files.isRegularFile(resolved) && isHtmlEntry) {
                resolved = canonicalRoot.resolve(SiteConstant.INDEX_HTML);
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
                    ? HttpHeaderConstant.NO_CACHE_HEADER_VALUE
                    : HttpHeaderConstant.IMMUTABLE_CACHE_HEADER_VALUE;

            return ResponseEntity.ok()
                    .contentType(mediaType)
                    .header(HttpHeaders.CACHE_CONTROL, cacheControl)
                    .header(HttpHeaderConstant.CONTENT_SECURITY_POLICY, SiteConstant.BASELINE_CSP_HEADER)
                    .body(new FileSystemResource(realFile));
        } catch (IOException e) {
            return ResponseEntity.notFound().build();
        }
    }
}
