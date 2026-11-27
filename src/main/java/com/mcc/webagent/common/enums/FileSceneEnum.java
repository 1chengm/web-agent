package com.mcc.webagent.common.enums;

import com.mcc.webagent.common.constant.FileConstant;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 通用文件上传场景策略枚举（与具体业务表完全解耦）。
 * 统一定义各上传场景的目录前缀、体积上限、允许的文件类型映射及是否允许浏览器内联预览。
 *
 * @author web-agent
 * @since 2026-11-27
 */
public enum FileSceneEnum {

    /**
     * 用户头像：仅允许安全图片类型，单文件上限 5 MB，支持内联预览。
     */
    AVATAR("avatars", FileConstant.AVATAR_MAX_BYTES, MimeMaps.IMAGE_MIME_MAP, true),

    /**
     * 对话图片：仅允许安全图片类型，单文件上限 10 MB，支持内联预览。
     */
    CHAT_IMAGE("chat-images", FileConstant.DEFAULT_MAX_BYTES, MimeMaps.IMAGE_MIME_MAP, true),

    /**
     * 通用附件：支持图片及常见文档/压缩包类型，单文件上限 20 MB，强制下载防止存储型 XSS。
     */
    ATTACHMENT("attachments", FileConstant.ATTACHMENT_MAX_BYTES, MimeMaps.ATTACHMENT_MIME_MAP, false),

    /**
     * 默认通用上传：支持图片及常见文档/压缩包类型，单文件上限 10 MB，非图片强制下载。
     */
    GENERAL(FileConstant.DEFAULT_UPLOAD_DIR, FileConstant.DEFAULT_MAX_BYTES, MimeMaps.ATTACHMENT_MIME_MAP, false);

    private final String defaultDir;
    private final long maxSizeBytes;
    private final Map<String, String> allowedMimeMap;
    private final boolean inlinePreview;

    FileSceneEnum(String defaultDir, long maxSizeBytes, Map<String, String> allowedMimeMap, boolean inlinePreview) {
        this.defaultDir = defaultDir;
        this.maxSizeBytes = maxSizeBytes;
        this.allowedMimeMap = allowedMimeMap;
        this.inlinePreview = inlinePreview;
    }

    public String getDefaultDir() {
        return defaultDir;
    }

    public long getMaxSizeBytes() {
        return maxSizeBytes;
    }

    public Map<String, String> getAllowedMimeMap() {
        return allowedMimeMap;
    }

    public boolean isInlinePreview() {
        return inlinePreview;
    }

    /**
     * 根据枚举名（不区分大小写）或目录别名解析对应的上传场景策略；
     * 若传入自定义安全目录名，则回退为 {@link #GENERAL} 策略以保持完全通用。
     *
     * @param dirOrScene 场景名或目录名（如 {@code AVATAR}、{@code avatars}、{@code attachments}）
     * @return 匹配到的上传场景枚举
     */
    public static FileSceneEnum fromDirOrScene(String dirOrScene) {
        if (dirOrScene == null || dirOrScene.isBlank()) {
            return GENERAL;
        }
        String normalized = dirOrScene.trim();
        for (FileSceneEnum scene : values()) {
            if (scene.name().equalsIgnoreCase(normalized) || scene.defaultDir.equalsIgnoreCase(normalized)) {
                return scene;
            }
        }
        return GENERAL;
    }

    /**
     * 判断扩展名是否属于允许浏览器直接内联预览的安全图片类型。
     *
     * @param extension 小写文件扩展名（不含点号）
     * @return 安全图片扩展名返回 {@code true}
     */
    public static boolean isSafeInlineImageExtension(String extension) {
        if (extension == null || extension.isBlank()) {
            return false;
        }
        return MimeMaps.IMAGE_MIME_MAP.containsKey(extension.toLowerCase(Locale.ROOT));
    }

    /**
     * 根据扩展名查找标准 MIME 类型，未知扩展名返回 {@link FileConstant#DEFAULT_CONTENT_TYPE}。
     *
     * @param extension 文件扩展名（不含点号）
     * @return 标准 MIME 类型
     */
    public static String resolveContentTypeByExtension(String extension) {
        if (extension == null || extension.isBlank()) {
            return FileConstant.DEFAULT_CONTENT_TYPE;
        }
        return MimeMaps.ATTACHMENT_MIME_MAP.getOrDefault(
                extension.toLowerCase(Locale.ROOT), FileConstant.DEFAULT_CONTENT_TYPE);
    }

    /**
     * 场景允许的扩展名与 MIME 类型映射表。
     */
    private static final class MimeMaps {

        private static final Map<String, String> IMAGE_MIME_MAP = Map.of(
                "png", "image/png",
                "jpg", "image/jpeg",
                "jpeg", "image/jpeg",
                "gif", "image/gif",
                "webp", "image/webp");

        private static final Map<String, String> ATTACHMENT_MIME_MAP = buildAttachmentMimeMap();

        private static Map<String, String> buildAttachmentMimeMap() {
            Map<String, String> map = new LinkedHashMap<>(24);
            map.putAll(IMAGE_MIME_MAP);
            map.put("pdf", "application/pdf");
            map.put("txt", "text/plain");
            map.put("md", "text/markdown");
            map.put("csv", "text/csv");
            map.put("json", "application/json");
            map.put("zip", "application/zip");
            map.put("doc", "application/msword");
            map.put("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
            map.put("xls", "application/vnd.ms-excel");
            map.put("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
            map.put("ppt", "application/vnd.ms-powerpoint");
            map.put("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation");
            return Map.copyOf(map);
        }

        private MimeMaps() {
        }
    }
}
