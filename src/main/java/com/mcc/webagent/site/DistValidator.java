package com.mcc.webagent.site;

import com.mcc.webagent.common.constant.SiteConsts;
import com.mcc.webagent.config.WebAgentProperties;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.springframework.stereotype.Component;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * 静态构建产物安全与路径校验器：
 * 校验 {@code index.html} 存在、禁止 {@code /assets/} 绝对路径、禁止外链 CDN {@code <script>}、
 * 禁止软硬链接与路径穿越、禁止 {@code .env} 及常见密钥特征、限制文件数与总体积。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
public class DistValidator {

    private static final Pattern ABSOLUTE_ASSET_REF = Pattern.compile(
            "(?:src|href)\\s*=\\s*[\"']/assets/", Pattern.CASE_INSENSITIVE);
    private static final Pattern EXTERNAL_SCRIPT_TAG = Pattern.compile(
            "<script\\b[^>]*\\bsrc\\s*=\\s*[\"']https?://", Pattern.CASE_INSENSITIVE);
    private static final Pattern SECRET_SK_PATTERN = Pattern.compile(
            "\\bsk-[A-Za-z0-9._-]{16,}\\b");
    private static final Pattern SECRET_KEY_NAMES = Pattern.compile(
            "\\b(DASHSCOPE_API_KEY|MINIO_SECRET_KEY|SPRING_DATASOURCE_PASSWORD"
                    + "|SPRING_DATA_REDIS_PASSWORD|JWT_SECRET|OPENAI-API)\\b");
    private static final Pattern PRIVATE_KEY_HEADER = Pattern.compile(
            "-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----");

    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            ".html", ".htm", ".js", ".mjs", ".cjs", ".css", ".json", ".svg", ".txt", ".xml", ".map");

    private final WebAgentProperties.Site siteProps;

    /**
     * 校验结果封装。
     *
     * @param valid       是否校验通过
     * @param fileCount   有效文件总数
     * @param totalBytes  解压总字节数
     * @param contentHash 产物内容确定性 SHA-256 摘要
     * @param errors      失败原因列表
     */
    public record ValidationResult(
            boolean valid,
            int fileCount,
            long totalBytes,
            String contentHash,
            List<String> errors) {
    }

    public DistValidator(WebAgentProperties properties) {
        this.siteProps = properties.getSite();
    }

    /**
     * 对打包的 {@code dist.tar.gz} 执行全量安全与路径校验。
     *
     * @param distTarGz 构建产物压缩包字节
     * @return 校验结果
     */
    public ValidationResult validate(byte[] distTarGz) {
        if (distTarGz == null || distTarGz.length == 0) {
            return new ValidationResult(false, 0, 0L, "", List.of("dist 归档为空"));
        }

        int maxFiles = siteProps.getMaxFiles() > 0 ? siteProps.getMaxFiles() : SiteConsts.DEFAULT_MAX_FILES;
        long maxBytes = siteProps.getMaxTotalBytes() > 0
                ? siteProps.getMaxTotalBytes()
                : SiteConsts.DEFAULT_MAX_TOTAL_BYTES;

        List<String> errors = new ArrayList<>(8);
        Map<String, byte[]> sortedFiles = new TreeMap<>();
        int fileCount = 0;
        long totalBytes = 0L;
        boolean hasIndexHtml = false;

        try (ByteArrayInputStream bais = new ByteArrayInputStream(distTarGz);
             BufferedInputStream bis = new BufferedInputStream(bais);
             GzipCompressorInputStream gzis = new GzipCompressorInputStream(bis);
             TarArchiveInputStream tais = new TarArchiveInputStream(gzis)) {

            TarArchiveEntry entry;
            while ((entry = tais.getNextEntry()) != null) {
                if (entry.isSymbolicLink() || entry.isLink()) {
                    errors.add("产物禁止包含软链或硬链：" + entry.getName());
                    continue;
                }
                String normalized = normalizeArchivePath(entry.getName());
                if (normalized == null) {
                    errors.add("检测到非法路径（路径穿越或绝对路径）：" + entry.getName());
                    continue;
                }
                if (normalized.isEmpty() || entry.isDirectory()) {
                    continue;
                }
                if (!entry.isFile()) {
                    errors.add("产物包含不支持的非常规文件项：" + normalized);
                    continue;
                }
                if (isForbiddenDotEnv(normalized)) {
                    errors.add("产物禁止包含 .env 敏感文件：" + normalized);
                    continue;
                }

                fileCount++;
                if (fileCount > maxFiles) {
                    errors.add("产物文件数量超过上限（" + maxFiles + "）");
                    break;
                }

                long declaredSize = entry.getSize();
                if (declaredSize < 0L || totalBytes + declaredSize > maxBytes) {
                    errors.add("产物解压总体积超过上限（" + maxBytes + " 字节）");
                    break;
                }

                byte[] content = tais.readNBytes((int) Math.min(declaredSize + 1L, maxBytes - totalBytes + 1L));
                totalBytes += content.length;
                if (totalBytes > maxBytes) {
                    errors.add("产物解压总体积超过上限（" + maxBytes + " 字节）");
                    break;
                }

                sortedFiles.put(normalized, content);
                if (SiteConsts.INDEX_HTML.equals(normalized)) {
                    hasIndexHtml = true;
                    validateIndexHtml(new String(content, StandardCharsets.UTF_8), errors);
                }
                if (isTextFile(normalized)) {
                    checkSensitivePatterns(normalized, new String(content, StandardCharsets.UTF_8), errors);
                }
            }
        } catch (IOException e) {
            errors.add("读取 dist.tar.gz 失败：" + e.getMessage());
        }

        if (!hasIndexHtml) {
            errors.add("产物根目录缺少 index.html");
        }

        String hash = computeDeterministicHash(sortedFiles);
        return new ValidationResult(errors.isEmpty(), fileCount, totalBytes, hash, List.copyOf(errors));
    }

    /**
     * 规范化归档内路径并防御路径穿越；非法路径返回 {@code null}。
     *
     * @param rawName 归档原始条目名
     * @return 规范化后的相对路径，非法时返回 {@code null}
     */
    public static String normalizeArchivePath(String rawName) {
        if (rawName == null || rawName.indexOf('\0') >= 0 || rawName.contains("\\")) {
            return null;
        }
        String p = rawName;
        while (p.startsWith("./")) {
            p = p.substring(2);
        }
        if (".".equals(p) || p.isEmpty()) {
            return "";
        }
        if (p.startsWith("/")) {
            return null;
        }
        String[] segments = p.split("/");
        List<String> clean = new ArrayList<>(segments.length);
        for (String seg : segments) {
            if (seg.isEmpty() || ".".equals(seg)) {
                continue;
            }
            if ("..".equals(seg)) {
                return null;
            }
            clean.add(seg);
        }
        return String.join("/", clean);
    }

    /**
     * 检查规范化路径是否命中禁止的 {@code .env} / {@code .env.*} 文件。
     *
     * @param normalizedPath 规范化相对路径
     * @return 命中返回 {@code true}
     */
    public static boolean isForbiddenDotEnv(String normalizedPath) {
        String[] segments = normalizedPath.split("/");
        for (String seg : segments) {
            String lower = seg.toLowerCase(Locale.ROOT);
            if (".env".equals(lower) || lower.startsWith(".env.")) {
                return true;
            }
        }
        return false;
    }

    private static void validateIndexHtml(String html, List<String> errors) {
        if (ABSOLUTE_ASSET_REF.matcher(html).find()) {
            errors.add("dist/index.html 包含绝对路径 /assets/，vite.config.ts 必须配置 base: './'");
        }
        if (EXTERNAL_SCRIPT_TAG.matcher(html).find()) {
            errors.add("dist/index.html 包含禁止的外链 CDN <script src=\"http(s)://...\">，请改用 pnpm add 本地打包");
        }
    }

    private static void checkSensitivePatterns(String path, String text, List<String> errors) {
        if (SECRET_SK_PATTERN.matcher(text).find()) {
            errors.add("产物中检测到疑似 API Key（sk-...）特征：" + path);
        }
        if (SECRET_KEY_NAMES.matcher(text).find()) {
            errors.add("产物中检测到服务端敏感环境变量标识：" + path);
        }
        if (PRIVATE_KEY_HEADER.matcher(text).find()) {
            errors.add("产物中检测到私钥内容：" + path);
        }
    }

    private static boolean isTextFile(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        for (String ext : TEXT_EXTENSIONS) {
            if (lower.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    private static String computeDeterministicHash(Map<String, byte[]> sortedFiles) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (Map.Entry<String, byte[]> e : sortedFiles.entrySet()) {
                md.update(e.getKey().getBytes(StandardCharsets.UTF_8));
                md.update((byte) 0);
                md.update(e.getValue());
                md.update((byte) 0);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 算法不可用", e);
        }
    }
}
