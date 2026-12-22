package com.mcc.webagent.common.util;

import com.mcc.webagent.common.constant.FileConstant;
import com.mcc.webagent.common.enums.FileSceneEnum;
import com.mcc.webagent.model.po.ArtifactPO;
import com.mcc.webagent.model.vo.WorkspaceFileArtifactVO;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 产物文件名清洗、扩展名提取、预览模式判定、摘要计算与视图转换无状态工具类。
 * 供 Controller / Service / Manager 统一复用，避免跨层静态引用 Manager。
 *
 * @author web-agent
 * @since 2026-12-20
 */
public final class ArtifactFileUtils {

    private static final Map<String, String> EXTRA_MIME_MAP = Map.ofEntries(
            Map.entry("svg", "image/svg+xml"),
            Map.entry("html", "text/html; charset=utf-8"),
            Map.entry("htm", "text/html; charset=utf-8"),
            Map.entry("tsv", "text/tab-separated-values; charset=utf-8"),
            Map.entry("py", "text/x-python; charset=utf-8"),
            Map.entry("js", "text/javascript; charset=utf-8"),
            Map.entry("ts", "text/typescript; charset=utf-8"),
            Map.entry("xml", "application/xml; charset=utf-8"),
            Map.entry("yaml", "application/yaml; charset=utf-8"),
            Map.entry("yml", "application/yaml; charset=utf-8"),
            Map.entry("sql", "text/plain; charset=utf-8"),
            Map.entry("sh", "text/plain; charset=utf-8"),
            Map.entry("css", "text/css; charset=utf-8"),
            Map.entry("log", "text/plain; charset=utf-8"),
            Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
            Map.entry("xls", "application/vnd.ms-excel"),
            Map.entry("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"));

    private ArtifactFileUtils() {
    }

    public static WorkspaceFileArtifactVO toWorkspaceFileVO(ArtifactPO po) {
        Map<String, Object> meta = po.getMeta() != null ? po.getMeta() : Collections.emptyMap();
        String sourcePath = meta.get("sourcePath") instanceof String s ? s : po.getFilename();
        String extension = meta.get("extension") instanceof String s ? s : extractExtension(po.getFilename());
        String storedPreviewMode = meta.get("previewMode") instanceof String s ? s : null;
        String resolvedPreviewMode = resolvePreviewMode(extension);
        String previewMode = (storedPreviewMode == null
                || storedPreviewMode.isBlank()
                || "binary".equalsIgnoreCase(storedPreviewMode)
                || "download".equalsIgnoreCase(storedPreviewMode))
                ? resolvedPreviewMode
                : storedPreviewMode;
        String description = meta.get("description") instanceof String s ? s : null;
        return WorkspaceFileArtifactVO.builder()
                .artifactId(po.getId())
                .title(po.getTitle() != null && !po.getTitle().isBlank() ? po.getTitle() : po.getFilename())
                .filename(po.getFilename())
                .sourcePath(sourcePath)
                .contentType(po.getContentType())
                .sizeBytes(po.getSizeBytes())
                .extension(extension)
                .previewMode(previewMode)
                .description(description)
                .previewUrl("/api/artifacts/" + po.getId() + "/raw")
                .downloadUrl("/api/artifacts/" + po.getId() + "/download")
                .createdAt(po.getCreatedAt())
                .build();
    }

    public static String resolvePreviewMode(String extension) {
        if (extension == null || extension.isBlank()) {
            return "binary";
        }
        return switch (extension.toLowerCase(Locale.ROOT)) {
            case "png", "jpg", "jpeg", "webp", "gif" -> "image";
            case "svg" -> "svg";
            case "pdf" -> "pdf";
            case "docx" -> "docx";
            case "xlsx", "xls" -> "excel";
            case "pptx" -> "pptx";
            case "md", "markdown" -> "markdown";
            case "csv", "tsv" -> "csv";
            case "html", "htm" -> "html";
            case "txt", "json", "xml", "yaml", "yml", "py", "js", "ts", "tsx", "jsx", "vue",
                    "java", "sh", "bash", "sql", "css", "scss", "toml", "ini", "log" -> "code";
            default -> "binary";
        };
    }

    public static String extractExtension(String filename) {
        if (filename == null || filename.isBlank()) {
            return "";
        }
        int dot = filename.lastIndexOf('.');
        if (dot <= 0 || dot == filename.length() - 1) {
            return "";
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static String sanitizeFilename(String rawFilename, Long fallbackId) {
        String base = rawFilename != null ? rawFilename.trim().replace('\\', '/') : "";
        int slash = base.lastIndexOf('/');
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        base = base.replaceAll("[\\x00-\\x1f<>:\"|?*]", "_").trim();
        while (base.startsWith(".")) {
            base = base.substring(1);
        }
        if (base.isEmpty()) {
            base = fallbackId != null ? ("upload-" + fallbackId) : "file";
        }
        if (base.length() > 120) {
            String ext = extractExtension(base);
            String prefix = base.substring(0, Math.max(1, 110 - ext.length()));
            base = ext.isEmpty() ? prefix : (prefix + "." + ext);
        }
        return base;
    }

    public static String deduplicateFilename(String candidate, Set<String> usedNames) {
        if (usedNames.add(candidate.toLowerCase(Locale.ROOT))) {
            return candidate;
        }
        String ext = extractExtension(candidate);
        String stem = ext.isEmpty() ? candidate : candidate.substring(0, candidate.length() - ext.length() - 1);
        for (int i = 2; i < 1000; i++) {
            String next = ext.isEmpty() ? (stem + "_" + i) : (stem + "_" + i + "." + ext);
            if (usedNames.add(next.toLowerCase(Locale.ROOT))) {
                return next;
            }
        }
        String fallback = UUID.randomUUID().toString().substring(0, 8) + "_" + candidate;
        usedNames.add(fallback.toLowerCase(Locale.ROOT));
        return fallback;
    }

    public static String sha256Hex(byte[] data) {
        if (data == null) {
            return "";
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(data));
        } catch (NoSuchAlgorithmException e) {
            return "";
        }
    }

    /**
     * 综合文件头魔数（PNG/JPEG/PDF）与扩展名映射推断安全 Content-Type。
     */
    public static String resolveContentType(String ext, byte[] content) {
        if (content != null && content.length >= 4) {
            if (content[0] == (byte) 0x89 && content[1] == 0x50 && content[2] == 0x4E && content[3] == 0x47) {
                return "image/png";
            }
            if (content[0] == (byte) 0xFF && content[1] == (byte) 0xD8 && content[2] == (byte) 0xFF) {
                return "image/jpeg";
            }
            if (content[0] == 0x25 && content[1] == 0x50 && content[2] == 0x44 && content[3] == 0x46) {
                return "application/pdf";
            }
        }
        if (ext != null && EXTRA_MIME_MAP.containsKey(ext.toLowerCase(Locale.ROOT))) {
            return EXTRA_MIME_MAP.get(ext.toLowerCase(Locale.ROOT));
        }
        String fromScene = FileSceneEnum.resolveContentTypeByExtension(ext);
        return fromScene != null ? fromScene : FileConstant.DEFAULT_CONTENT_TYPE;
    }

    /**
     * 静默递归删除临时目录及其下全部文件。
     */
    public static void deleteDirectoryQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 清理临时目录失败忽略
                }
            });
        } catch (IOException ignored) {
            // 清理临时目录失败忽略
        }
    }
}
