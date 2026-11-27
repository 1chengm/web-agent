package com.mcc.webagent.common.constant;

import java.util.Set;

/**
 * 静态站点托管、预演发布与源码浏览相关常量类。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public final class SiteConstant {

    /**
     * 默认站点标题。
     */
    public static final String DEFAULT_SITE_TITLE = "我的应用";

    /**
     * 站点标题最大长度。
     */
    public static final int MAX_SITE_TITLE_LENGTH = 120;

    /**
     * 站点根目录下的子目录名（{@code webagent.site.root-dir/sites}）。
     */
    public static final String SITES_DIR_NAME = "sites";

    /**
     * 线上生效版本的软链或目录名。
     */
    public static final String CURRENT_LINK_NAME = "current";

    /**
     * 版本目录前缀（格式：v{n}）。
     */
    public static final String VERSION_PREFIX = "v";

    /**
     * 不可变源码目录后缀（格式：v{n}-src）。
     */
    public static final String SRC_DIR_SUFFIX = "-src";

    /**
     * 站点入口 HTML 文件名。
     */
    public static final String INDEX_HTML = "index.html";

    /**
     * 线上站点访问 URL 路径前缀。
     */
    public static final String LIVE_URL_PREFIX = "/sites/";

    /**
     * 预演站点访问 URL 路径前缀。
     */
    public static final String PREVIEW_URL_PREFIX = "/sites-preview/";

    /**
     * tar.gz 归档包的 MIME 类型。
     */
    public static final String GZIP_CONTENT_TYPE = "application/gzip";

    /**
     * ZIP 归档包的 MIME 类型。
     */
    public static final String ZIP_CONTENT_TYPE = "application/zip";

    /**
     * 源码 ZIP 下载响应的缓存控制头。
     */
    public static final String ZIP_CACHE_CONTROL = "private, max-age=3600";

    /**
     * 源码 ZIP 在对象存储中的对象键前缀。
     */
    public static final String ZIP_OBJECT_KEY_PREFIX = "site-zips/";

    /**
     * 源码 ZIP 在对象存储中的对象键后缀。
     */
    public static final String ZIP_OBJECT_KEY_SUFFIX = "-src.zip";

    /**
     * ZIP 文件扩展名。
     */
    public static final String ZIP_FILE_EXTENSION = ".zip";

    /**
     * 站点标题缺失时的默认 ZIP 文件名前缀。
     */
    public static final String DEFAULT_ZIP_BASE_PREFIX = "web-agent-site-";

    /**
     * ZIP 下载文件名中站点标题部分的最大长度。
     */
    public static final int MAX_ZIP_FILENAME_BASE_LENGTH = 48;

    /**
     * 打包源码 ZIP 时内存输出流初始容量（32 KB）。
     */
    public static final int INITIAL_ZIP_BUFFER_BYTES = 32 * 1024;

    /**
     * 单次 dist 构建产物默认最大文件数。
     */
    public static final int DEFAULT_MAX_FILES = 500;

    /**
     * 单次 dist 构建产物默认最大解压总字节数（50 MB）。
     */
    public static final long DEFAULT_MAX_TOTAL_BYTES = 50L * 1024 * 1024;

    /**
     * 源码查看接口允许读取的单文件最大字节数（2 MB）。
     */
    public static final long MAX_CODE_READ_BYTES = 2L * 1024 * 1024;

    /**
     * 源码归档与目录树浏览时排除的目录名集合。
     */
    public static final Set<String> EXCLUDED_SOURCE_DIRS = Set.of("node_modules", "dist", ".git");

    /**
     * 目录树节点类型：目录。
     */
    public static final String NODE_TYPE_DIRECTORY = "directory";

    /**
     * 目录树节点类型：普通文件。
     */
    public static final String NODE_TYPE_FILE = "file";

    /**
     * 与 {@code docs/nginx-sites.conf} 对齐的基线内容安全策略（CSP）响应头。
     */
    public static final String BASELINE_CSP_HEADER =
            "default-src 'self' data: blob: https:; script-src 'self' 'unsafe-inline'; "
                    + "style-src 'self' 'unsafe-inline'; img-src 'self' data: blob: https:; "
                    + "font-src 'self' data: https:; connect-src 'none'; form-action 'none'; "
                    + "object-src 'none'; base-uri 'self'; frame-ancestors 'self';";

    private SiteConstant() {
    }
}
