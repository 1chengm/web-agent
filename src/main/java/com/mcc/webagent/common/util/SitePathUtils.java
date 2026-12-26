package com.mcc.webagent.common.util;

import com.mcc.webagent.common.constant.SiteConstant;
import com.mcc.webagent.config.WebAgentProperties;

import java.nio.file.Path;

/**
 * 站点预览 URL、正式发布 URL 与本地目录路径拼装工具类。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public final class SitePathUtils {

    private SitePathUtils() {
    }

    /**
     * 生成站点版本预览 URL（{@code {sandboxOrigin}/sites-preview/{uid}/{siteId}/v{version}/}）。
     */
    public static String previewUrl(WebAgentProperties.Site siteProps, Long userId, Long siteId, Integer version) {
        if (userId == null || siteId == null || version == null) {
            return null;
        }
        String base = siteProps != null ? siteProps.resolveSandboxOrigin() : "";
        return base + SiteConstant.PREVIEW_URL_PREFIX + userId + "/" + siteId + "/"
                + SiteConstant.VERSION_PREFIX + version + "/";
    }

    /**
     * 生成正式发布站点 URL（{@code {sandboxOrigin}/sites/{uid}/{siteId}/}）。
     */
    public static String publishUrl(WebAgentProperties.Site siteProps, Long userId, Long siteId) {
        if (userId == null || siteId == null) {
            return null;
        }
        String base = siteProps != null ? siteProps.resolveSandboxOrigin() : "";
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
}
