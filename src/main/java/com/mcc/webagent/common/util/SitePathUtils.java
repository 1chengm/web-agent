package com.mcc.webagent.common.util;

import com.mcc.webagent.common.constant.SiteConstant;
import com.mcc.webagent.config.WebAgentProperties;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 站点预览 URL、正式发布 URL、本地目录路径及请求 URI 安全解析纯静态工具类。
 * 与静态托管路径规则同源维护，杜绝规则漂移。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public final class SitePathUtils {

    private static final Pattern LIVE_SITE_URI = Pattern.compile("^/sites/([0-9]+)/([0-9]+)(/.*)?$");
    private static final Pattern PREVIEW_SITE_URI = Pattern.compile("^/sites-preview/([0-9]+)/([0-9]+)/v([0-9]+)(/.*)?$");

    /**
     * 站点静态资源访问目标不可变值对象。
     *
     * @param live    {@code true} 表示正式发布路径 {@code /sites/}，{@code false} 表示预演路径 {@code /sites-preview/}
     * @param userId  归属用户 ID
     * @param siteId  站点 ID
     * @param version 预演版本号（仅预演路径非空）
     */
    public record SiteAccessTarget(boolean live, long userId, long siteId, Integer version) {
    }

    private SitePathUtils() {
    }

    /**
     * 解析并安全校验静态站点访问 URI，拦截路径穿越、编码绕过与 {@code -src} 源码目录。
     *
     * @param originalUri 原始请求 URI
     * @return 合法访问目标；非法或存在安全风险时返回 {@link Optional#empty()}
     */
    public static Optional<SiteAccessTarget> parseAccessTarget(String originalUri) {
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
     * 从合法且安全的站点请求 URI 中提取归属用户 ID。
     *
     * @param originalUri 原始请求 URI
     * @return 合法正整数用户 ID，非法时返回空
     */
    public static Optional<Long> extractAuthorizedPathUserId(String originalUri) {
        return parseAccessTarget(originalUri).map(SiteAccessTarget::userId);
    }

    /**
     * 生成不可变版本预览路径（{@code /sites-preview/{uid}/{siteId}/v{version}/}）。
     */
    public static String previewUrl(WebAgentProperties.Site siteProps, Long userId, Long siteId, Integer version) {
        if (userId == null || siteId == null || version == null) {
            return null;
        }
        String base = normalizeBase(siteProps != null ? siteProps.getPreviewBaseUrl() : null);
        return base + SiteConstant.PREVIEW_URL_PREFIX + userId + "/" + siteId + "/"
                + SiteConstant.VERSION_PREFIX + version + "/";
    }

    /**
     * 生成正式发布站点路径（{@code /sites/{uid}/{siteId}/}）。
     */
    public static String publishUrl(WebAgentProperties.Site siteProps, Long userId, Long siteId) {
        if (userId == null || siteId == null) {
            return null;
        }
        String base = normalizeBase(siteProps != null ? siteProps.getPublishBaseUrl() : null);
        return base + SiteConstant.LIVE_URL_PREFIX + userId + "/" + siteId + "/";
    }

    /**
     * 返回站点根目录 {@code {rootDir}/sites}。
     */
    public static Path sitesBaseDir(WebAgentProperties.Site siteProps) {
        return sitesBaseDir(siteProps != null ? siteProps.getRootDir() : "/data");
    }

    /**
     * 返回站点根目录 {@code {rootDir}/sites}。
     */
    public static Path sitesBaseDir(String rootDir) {
        String effectiveRoot = (rootDir != null && !rootDir.isBlank()) ? rootDir : "/data";
        return Path.of(effectiveRoot).resolve(SiteConstant.SITES_DIR_NAME);
    }

    /**
     * 返回指定站点的本地根目录 {@code {rootDir}/sites/{userId}/{siteId}}。
     */
    public static Path siteDir(WebAgentProperties.Site siteProps, Long userId, Long siteId) {
        return sitesBaseDir(siteProps).resolve(String.valueOf(userId)).resolve(String.valueOf(siteId));
    }

    /**
     * 返回不可变构建产物目录 {@code v{version}}。
     */
    public static Path versionDistDir(WebAgentProperties.Site siteProps, Long userId, Long siteId, int version) {
        return siteDir(siteProps, userId, siteId).resolve(SiteConstant.VERSION_PREFIX + version);
    }

    /**
     * 返回不可变源码快照目录 {@code v{version}-src}。
     */
    public static Path versionSrcDir(WebAgentProperties.Site siteProps, Long userId, Long siteId, int version) {
        return siteDir(siteProps, userId, siteId)
                .resolve(SiteConstant.VERSION_PREFIX + version + SiteConstant.SRC_DIR_SUFFIX);
    }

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
                || lower.contains(SiteConstant.SRC_DIR_SUFFIX);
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

    private static String normalizeBase(String base) {
        if (base == null || base.isBlank()) {
            return "";
        }
        String trimmed = base.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
