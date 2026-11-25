package com.mcc.webagent.site;

import com.mcc.webagent.common.constant.SiteConsts;
import com.mcc.webagent.config.WebAgentProperties;
import org.springframework.stereotype.Component;

import java.nio.file.Path;

/**
 * 站点预览 URL、正式发布 URL 与本地目录路径构建器。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
public class SiteUrlBuilder {

    private final WebAgentProperties.Site siteProps;

    public SiteUrlBuilder(WebAgentProperties properties) {
        this.siteProps = properties.getSite();
    }

    /**
     * 生成不可变版本预览路径（{@code /sites-preview/{uid}/{siteId}/v{version}/}）。
     *
     * @param userId  用户 ID
     * @param siteId  站点 ID
     * @param version 版本号
     * @return 预览 URL，任一参数为空时返回 {@code null}
     */
    public String previewUrl(Long userId, Long siteId, Integer version) {
        if (userId == null || siteId == null || version == null) {
            return null;
        }
        String base = normalizeBase(siteProps.getPreviewBaseUrl());
        return base + SiteConsts.PREVIEW_URL_PREFIX + userId + "/" + siteId + "/"
                + SiteConsts.VERSION_PREFIX + version + "/";
    }

    /**
     * 生成正式发布站点路径（{@code /sites/{uid}/{siteId}/}）。
     *
     * @param userId 用户 ID
     * @param siteId 站点 ID
     * @return 发布 URL，任一参数为空时返回 {@code null}
     */
    public String publishUrl(Long userId, Long siteId) {
        if (userId == null || siteId == null) {
            return null;
        }
        String base = normalizeBase(siteProps.getPublishBaseUrl());
        return base + SiteConsts.LIVE_URL_PREFIX + userId + "/" + siteId + "/";
    }

    /**
     * 返回站点根目录 {@code {rootDir}/sites}。
     *
     * @return 根目录路径
     */
    public Path sitesBaseDir() {
        return Path.of(siteProps.getRootDir()).resolve(SiteConsts.SITES_DIR_NAME);
    }

    /**
     * 返回指定站点的本地根目录 {@code {rootDir}/sites/{userId}/{siteId}}。
     *
     * @param userId 用户 ID
     * @param siteId 站点 ID
     * @return 站点目录路径
     */
    public Path siteDir(Long userId, Long siteId) {
        return sitesBaseDir().resolve(String.valueOf(userId)).resolve(String.valueOf(siteId));
    }

    /**
     * 返回不可变构建产物目录 {@code v{version}}。
     *
     * @param userId  用户 ID
     * @param siteId  站点 ID
     * @param version 版本号
     * @return 产物目录路径
     */
    public Path versionDistDir(Long userId, Long siteId, int version) {
        return siteDir(userId, siteId).resolve(SiteConsts.VERSION_PREFIX + version);
    }

    /**
     * 返回不可变源码快照目录 {@code v{version}-src}。
     *
     * @param userId  用户 ID
     * @param siteId  站点 ID
     * @param version 版本号
     * @return 源码目录路径
     */
    public Path versionSrcDir(Long userId, Long siteId, int version) {
        return siteDir(userId, siteId).resolve(SiteConsts.VERSION_PREFIX + version + SiteConsts.SRC_DIR_SUFFIX);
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
