package com.mcc.webagent.common.util;

import com.mcc.webagent.common.constant.SiteConstant;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 安全的 tar.gz / ZIP 归档解压、打包与路径安全校验工具类。
 * 强制校验防路径穿越（Zip-Slip）、拒绝符号链接、源码包自动排除 {@code node_modules/dist/.git/.env*}，
 * 并通过临时目录原子重命名落盘目标目录。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public final class ArchiveExtractorUtils {

    private static final int COPY_BUFFER_SIZE = 8192;

    private ArchiveExtractorUtils() {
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

    /**
     * 从字节数组原子解压 tar.gz 归档到目标目录。
     *
     * @param tarGzBytes      归档字节数组
     * @param targetDir       目标落盘目录
     * @param isSourceArchive 是否为源码归档（为 true 时跳过排除目录及软链）
     * @param maxFiles        最大允许文件数
     * @param maxTotalBytes   最大允许解压总字节数
     * @throws IOException 解压或安全校验失败时抛出
     */
    public static void extractTarGzAtomically(
            byte[] tarGzBytes,
            Path targetDir,
            boolean isSourceArchive,
            int maxFiles,
            long maxTotalBytes) throws IOException {
        try (InputStream in = new ByteArrayInputStream(tarGzBytes)) {
            extractTarGzAtomically(in, targetDir, isSourceArchive, maxFiles, maxTotalBytes);
        }
    }

    /**
     * 从输入流原子解压 tar.gz 归档到目标目录。
     *
     * @param tarGzStream     归档输入流
     * @param targetDir       目标落盘目录
     * @param isSourceArchive 是否为源码归档
     * @param maxFiles        最大允许文件数
     * @param maxTotalBytes   最大允许解压总字节数
     * @throws IOException 解压或安全校验失败时抛出
     */
    public static void extractTarGzAtomically(
            InputStream tarGzStream,
            Path targetDir,
            boolean isSourceArchive,
            int maxFiles,
            long maxTotalBytes) throws IOException {

        Path parent = targetDir.toAbsolutePath().normalize().getParent();
        if (parent == null) {
            throw new IOException("目标目录非法: " + targetDir);
        }
        Files.createDirectories(parent);

        Path stagingDir = parent.resolve(targetDir.getFileName() + ".tmp-" + UUID.randomUUID());
        Files.createDirectories(stagingDir);

        boolean success = false;
        try {
            extractInto(tarGzStream, stagingDir, isSourceArchive, maxFiles, maxTotalBytes);
            if (Files.exists(targetDir)) {
                deleteRecursively(targetDir);
            }
            try {
                Files.move(stagingDir, targetDir, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException atomicEx) {
                Files.move(stagingDir, targetDir, StandardCopyOption.REPLACE_EXISTING);
            }
            success = true;
        } finally {
            if (!success && Files.exists(stagingDir)) {
                deleteRecursively(stagingDir);
            }
        }
    }

    /**
     * 使用 Apache Commons Compress 将不可变源码目录安全打包为标准 UTF-8 ZIP 字节数组。
     * 自动跳过符号链接、{@code .env*} 敏感文件以及 {@link SiteConstant#EXCLUDED_SOURCE_DIRS} 目录，
     * 并强制开启 {@code UnicodeExtraFieldPolicy.ALWAYS} 以兼容 Windows / macOS / Linux 解压中文路径。
     *
     * @param srcRoot    源码根目录
     * @param rootFolder ZIP 内部顶层文件夹名称（为空时不加前缀）
     * @return ZIP 压缩包字节数组
     * @throws IOException 遍历目录或写入压缩流失败时抛出
     */
    public static byte[] packDirectoryToZip(Path srcRoot, String rootFolder) throws IOException {
        Path canonicalRoot = srcRoot.toRealPath();
        String prefix = (rootFolder != null && !rootFolder.isBlank()) ? rootFolder + "/" : "";
        ByteArrayOutputStream out = new ByteArrayOutputStream(SiteConstant.INITIAL_ZIP_BUFFER_BYTES);

        try (ZipArchiveOutputStream zos = new ZipArchiveOutputStream(out)) {
            zos.setEncoding(StandardCharsets.UTF_8.name());
            zos.setUseLanguageEncodingFlag(true);
            zos.setCreateUnicodeExtraFields(ZipArchiveOutputStream.UnicodeExtraFieldPolicy.ALWAYS);

            Files.walkFileTree(canonicalRoot, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (canonicalRoot.equals(dir)) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (Files.isSymbolicLink(dir)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    String dirName = dir.getFileName().toString();
                    String relPath = toPosixRelative(canonicalRoot, dir);
                    if (SiteConstant.EXCLUDED_SOURCE_DIRS.contains(dirName) || isForbiddenDotEnv(relPath)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    if (Files.isSymbolicLink(file) || !attrs.isRegularFile()) {
                        return FileVisitResult.CONTINUE;
                    }
                    String relPath = toPosixRelative(canonicalRoot, file);
                    if (isForbiddenDotEnv(relPath)) {
                        return FileVisitResult.CONTINUE;
                    }
                    Path realFile = file.toRealPath();
                    if (!realFile.startsWith(canonicalRoot)) {
                        return FileVisitResult.CONTINUE;
                    }
                    ZipArchiveEntry entry = new ZipArchiveEntry(prefix + relPath);
                    entry.setSize(attrs.size());
                    zos.putArchiveEntry(entry);
                    Files.copy(realFile, zos);
                    zos.closeArchiveEntry();
                    return FileVisitResult.CONTINUE;
                }
            });
            zos.finish();
        }
        return out.toByteArray();
    }

    /**
     * 递归删除指定目录及其下全部子文件。
     *
     * @param dir 待删除目录路径
     * @throws IOException 遍历目录失败时抛出
     */
    public static void deleteRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // 尽力清理，忽略单文件删除失败
                }
            });
        }
    }

    private static void extractInto(
            InputStream tarGzStream,
            Path destRoot,
            boolean isSourceArchive,
            int maxFiles,
            long maxTotalBytes) throws IOException {

        Path canonicalRoot = destRoot.toAbsolutePath().normalize();
        int fileCount = 0;
        long totalBytes = 0L;

        try (BufferedInputStream bis = new BufferedInputStream(tarGzStream);
             GzipCompressorInputStream gzis = new GzipCompressorInputStream(bis);
             TarArchiveInputStream tais = new TarArchiveInputStream(gzis)) {

            TarArchiveEntry entry;
            while ((entry = tais.getNextEntry()) != null) {
                if (entry.isSymbolicLink() || entry.isLink()) {
                    if (isSourceArchive) {
                        continue;
                    }
                    throw new IOException("禁止包含符号链接或硬链接条目: " + entry.getName());
                }

                String normalized = normalizeArchivePath(entry.getName());
                if (normalized == null) {
                    throw new IOException("非法归档路径: " + entry.getName());
                }
                if (normalized.isEmpty()) {
                    continue;
                }
                if (isForbiddenDotEnv(normalized)) {
                    if (isSourceArchive) {
                        continue;
                    }
                    throw new IOException("禁止包含 .env 文件: " + normalized);
                }
                if (isSourceArchive && isExcludedSourcePath(normalized)) {
                    continue;
                }

                Path resolved = canonicalRoot.resolve(normalized).normalize();
                if (!resolved.startsWith(canonicalRoot)) {
                    throw new IOException("归档条目路径越界: " + normalized);
                }

                if (entry.isDirectory()) {
                    Files.createDirectories(resolved);
                    continue;
                }
                if (!entry.isFile()) {
                    continue;
                }

                fileCount++;
                if (fileCount > maxFiles) {
                    throw new IOException("归档文件数超过上限: " + maxFiles);
                }

                Path fileParent = resolved.getParent();
                if (fileParent != null) {
                    Files.createDirectories(fileParent);
                }

                byte[] buf = new byte[COPY_BUFFER_SIZE];
                try (OutputStream out = Files.newOutputStream(resolved)) {
                    int read;
                    while ((read = tais.read(buf)) != -1) {
                        totalBytes += read;
                        if (totalBytes > maxTotalBytes) {
                            throw new IOException("归档解压总大小超过上限: " + maxTotalBytes);
                        }
                        out.write(buf, 0, read);
                    }
                }
            }
        }
    }

    private static boolean isExcludedSourcePath(String normalizedPath) {
        String firstSegment = normalizedPath.contains("/")
                ? normalizedPath.substring(0, normalizedPath.indexOf('/'))
                : normalizedPath;
        return SiteConstant.EXCLUDED_SOURCE_DIRS.contains(firstSegment);
    }

    private static String toPosixRelative(Path root, Path target) {
        return root.relativize(target).toString().replace('\\', '/');
    }
}
