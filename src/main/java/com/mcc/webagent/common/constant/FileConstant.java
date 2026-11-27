package com.mcc.webagent.common.constant;

import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.util.regex.Pattern;

/**
 * 通用文件上传与访问相关常量类。
 *
 * @author web-agent
 * @since 2026-11-27
 */
public final class FileConstant {

    /**
     * 默认上传目录。
     */
    public static final String DEFAULT_UPLOAD_DIR = "uploads";

    /**
     * 文件公开只读接口路径前缀。
     */
    public static final String VIEW_PATH_PREFIX = "/api/files/view/";

    /**
     * 批量上传单次允许的最大文件数量。
     */
    public static final int MAX_BATCH_UPLOAD_COUNT = 10;

    /**
     * 头像单文件大小上限（5 MB）。
     */
    public static final long AVATAR_MAX_BYTES = 5L * 1024L * 1024L;

    /**
     * 对话图片与通用上传单文件大小上限（10 MB）。
     */
    public static final long DEFAULT_MAX_BYTES = 10L * 1024L * 1024L;

    /**
     * 通用附件单文件大小上限（20 MB）。
     */
    public static final long ATTACHMENT_MAX_BYTES = 20L * 1024L * 1024L;

    /**
     * 原始文件名最大保留长度。
     */
    public static final int MAX_ORIGINAL_FILENAME_LENGTH = 128;

    /**
     * 默认兜底 MIME 类型。
     */
    public static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";

    /**
     * 静态上传文件浏览器缓存周期（7 天）。
     */
    public static final Duration VIEW_CACHE_DURATION = Duration.ofDays(7);

    /**
     * 业务目录名白名单正则（禁止路径穿越）。
     */
    public static final Pattern SAFE_DIR_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{1,32}$");

    /**
     * 对象键日期子目录格式器。
     */
    public static final DateTimeFormatter DATE_DIR_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd");

    private FileConstant() {
    }
}
