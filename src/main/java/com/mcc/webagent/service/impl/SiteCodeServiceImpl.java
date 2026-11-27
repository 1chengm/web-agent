package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.constant.SiteConstant;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.ArchiveExtractorUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.model.dto.SourceZipDTO;
import com.mcc.webagent.model.param.SiteFileQueryParam;
import com.mcc.webagent.model.param.SiteVersionParam;
import com.mcc.webagent.model.param.VersionDirParam;
import com.mcc.webagent.model.vo.FileTreeNodeVO;
import com.mcc.webagent.model.vo.SiteFileContentVO;
import com.mcc.webagent.model.vo.SiteVO;
import com.mcc.webagent.service.PublishService;
import com.mcc.webagent.service.SiteCodeService;
import com.mcc.webagent.service.SiteService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * {@link SiteCodeService} 默认实现：毫秒级直读不可变源码快照，绝不唤醒 Docker 容器；
 * 源码下载通过 Apache Commons Compress 打包为 UTF-8 ZIP 并归档至 MinIO 复用。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Service
@RequiredArgsConstructor
public class SiteCodeServiceImpl implements SiteCodeService {

    private static final Logger logger = LoggerFactory.getLogger(SiteCodeServiceImpl.class);

    private static final Pattern INVALID_FILENAME_CHARS_PATTERN = Pattern.compile("[\\\\/:*?\"<>|\\s]+");
    private static final Pattern MULTI_HYPHEN_PATTERN = Pattern.compile("-{2,}");
    private static final Pattern EDGE_HYPHEN_PATTERN = Pattern.compile("^-|-$");

    private final SiteService siteService;
    private final PublishService publishService;
    private final ObjectProvider<ObjectStorageManager> storageManagerProvider;
    private final WebAgentProperties properties;

    @Override
    public List<FileTreeNodeVO> listFiles(SiteVersionParam param) {
        int version = requirePositiveVersion(param != null ? param.getVersion() : null);
        Path srcRoot = publishService.ensureLocalVersionDir(
                new VersionDirParam(param.getUserId(), param.getSiteId(), version, true));
        try {
            return buildTree(srcRoot, srcRoot);
        } catch (IOException e) {
            throw new IllegalStateException(
                    "读取站点源码树失败，siteId=" + param.getSiteId() + ", version=" + version, e);
        }
    }

    @Override
    public SiteFileContentVO readFile(SiteFileQueryParam param) {
        String normalizedPath = validateAndNormalizeRelativePath(param != null ? param.getPath() : null);
        int version = requirePositiveVersion(param.getVersion());
        Path srcRoot = publishService.ensureLocalVersionDir(
                new VersionDirParam(param.getUserId(), param.getSiteId(), version, true));
        return readFileFromRoot(srcRoot, normalizedPath);
    }

    @Override
    public SourceZipDTO downloadSourceZip(SiteVersionParam param) {
        int version = requirePositiveVersion(param != null ? param.getVersion() : null);
        Long userId = param.getUserId();
        Long siteId = param.getSiteId();
        SiteVO site = siteService.getSite(userId, siteId);

        String filename = buildZipFilename(site, siteId, version);
        String objectKey = buildZipObjectKey(userId, siteId, version);

        Optional<byte[]> cachedZip = tryReadCachedZip(objectKey);
        if (cachedZip.isPresent()) {
            return new SourceZipDTO(filename, cachedZip.get());
        }

        Path srcRoot = publishService.ensureLocalVersionDir(
                new VersionDirParam(userId, siteId, version, true));
        String rootFolder = "site-" + siteId + "-" + SiteConstant.VERSION_PREFIX + version;
        byte[] zipBytes = packSourceZip(srcRoot, rootFolder, siteId, version);
        tryUploadZipCache(objectKey, zipBytes);
        return new SourceZipDTO(filename, zipBytes);
    }

    @Override
    public SiteFileContentVO readFileFromRoot(Path srcRoot, String rawPath) {
        String normalizedPath = validateAndNormalizeRelativePath(rawPath);
        try {
            Path canonicalRoot = srcRoot.toRealPath();
            Path target = canonicalRoot.resolve(normalizedPath).normalize();
            if (!target.startsWith(canonicalRoot)) {
                throw BusinessException.forbidden("路径超出源码根目录");
            }
            if (!Files.exists(target)) {
                throw BusinessException.notFound("文件不存在：" + normalizedPath);
            }
            if (Files.isSymbolicLink(target)) {
                throw BusinessException.forbidden("禁止访问软链接文件");
            }
            Path realTarget = target.toRealPath();
            if (!realTarget.startsWith(canonicalRoot)) {
                throw BusinessException.forbidden("解析后的真实路径超出源码根目录");
            }
            if (Files.isDirectory(realTarget)) {
                throw BusinessException.badRequest("目标路径为目录，非文本文件");
            }
            if (Files.size(realTarget) > SiteConstant.MAX_CODE_READ_BYTES) {
                throw BusinessException.badRequest("文件体积超过可读取上限");
            }
            String content = Files.readString(realTarget, StandardCharsets.UTF_8);
            return new SiteFileContentVO(normalizedPath, content);
        } catch (BusinessException e) {
            throw e;
        } catch (IOException e) {
            throw new IllegalStateException("读取源码文件失败：" + normalizedPath, e);
        }
    }

    public List<FileTreeNodeVO> buildTree(Path root, Path currentDir) throws IOException {
        if (!Files.isDirectory(currentDir)) {
            return Collections.emptyList();
        }
        List<Path> children;
        try (Stream<Path> stream = Files.list(currentDir)) {
            children = stream.toList();
        }

        List<FileTreeNodeVO> dirs = new ArrayList<>(children.size());
        List<FileTreeNodeVO> files = new ArrayList<>(children.size());

        for (Path child : children) {
            if (Files.isSymbolicLink(child)) {
                continue;
            }
            String name = child.getFileName().toString();
            String relPath = root.relativize(child).toString().replace('\\', '/');
            if (ArchiveExtractorUtils.isForbiddenDotEnv(relPath)) {
                continue;
            }
            if (Files.isDirectory(child)) {
                if (SiteConstant.EXCLUDED_SOURCE_DIRS.contains(name)) {
                    continue;
                }
                List<FileTreeNodeVO> subChildren = buildTree(root, child);
                dirs.add(new FileTreeNodeVO(name, relPath, SiteConstant.NODE_TYPE_DIRECTORY, null, subChildren));
            } else if (Files.isRegularFile(child)) {
                files.add(new FileTreeNodeVO(name, relPath, SiteConstant.NODE_TYPE_FILE, Files.size(child), null));
            }
        }

        dirs.sort(Comparator.comparing(FileTreeNodeVO::getName, String.CASE_INSENSITIVE_ORDER));
        files.sort(Comparator.comparing(FileTreeNodeVO::getName, String.CASE_INSENSITIVE_ORDER));

        List<FileTreeNodeVO> merged = new ArrayList<>(dirs.size() + files.size());
        merged.addAll(dirs);
        merged.addAll(files);
        return merged;
    }

    public static String validateAndNormalizeRelativePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw BusinessException.badRequest("文件路径不能为空");
        }
        String lower = rawPath.toLowerCase(Locale.ROOT);
        if (rawPath.indexOf('\0') >= 0
                || rawPath.contains("\\")
                || rawPath.contains(":")
                || rawPath.startsWith("/")
                || lower.contains("%2e")
                || lower.contains("%2f")
                || lower.contains("%5c")
                || lower.contains("%00")) {
            throw BusinessException.badRequest("非法文件路径");
        }

        String trimmed = rawPath;
        while (trimmed.startsWith("./")) {
            trimmed = trimmed.substring(2);
        }
        String[] segments = trimmed.split("/");
        List<String> clean = new ArrayList<>(segments.length);
        for (String seg : segments) {
            if (seg.isEmpty() || ".".equals(seg)) {
                continue;
            }
            if ("..".equals(seg)) {
                throw BusinessException.forbidden("禁止路径穿越访问");
            }
            clean.add(seg);
        }
        if (clean.isEmpty()) {
            throw BusinessException.badRequest("文件路径为空");
        }
        if (SiteConstant.EXCLUDED_SOURCE_DIRS.contains(clean.get(0))) {
            throw BusinessException.forbidden("禁止访问目录：" + clean.get(0));
        }
        String normalized = String.join("/", clean);
        if (ArchiveExtractorUtils.isForbiddenDotEnv(normalized)) {
            throw BusinessException.forbidden("禁止访问 .env 敏感文件");
        }
        return normalized;
    }

    private static int requirePositiveVersion(Integer version) {
        if (version == null || version <= 0) {
            throw BusinessException.badRequest("版本号必须为正整数");
        }
        return version;
    }

    private byte[] packSourceZip(Path srcRoot, String rootFolder, Long siteId, int version) {
        try {
            return ArchiveExtractorUtils.packDirectoryToZip(srcRoot, rootFolder);
        } catch (IOException e) {
            throw new IllegalStateException(
                    "打包 Vue 项目源码失败，siteId=" + siteId + ", version=" + version, e);
        }
    }

    private Optional<byte[]> tryReadCachedZip(String objectKey) {
        ObjectStorageManager storageManager = resolveStorageManager();
        String bucket = resolveBucket();
        if (storageManager == null || bucket == null) {
            return Optional.empty();
        }
        try {
            if (!storageManager.exists(bucket, objectKey)) {
                return Optional.empty();
            }
            try (InputStream in = storageManager.getObject(bucket, objectKey)) {
                return Optional.of(in.readAllBytes());
            }
        } catch (BusinessException | IOException e) {
            logger.warn("读取对象存储缓存源码 ZIP 失败，回退重新打包，objectKey={}, err={}",
                    objectKey, e.getMessage());
            return Optional.empty();
        }
    }

    private void tryUploadZipCache(String objectKey, byte[] zipBytes) {
        ObjectStorageManager storageManager = resolveStorageManager();
        String bucket = resolveBucket();
        if (storageManager == null || bucket == null) {
            return;
        }
        try {
            storageManager.ensureBucket(bucket);
            storageManager.putBytes(bucket, objectKey, zipBytes, SiteConstant.ZIP_CONTENT_TYPE);
            logger.info("已上传 Vue 源码 ZIP 到对象存储，bucket={}, objectKey={}, sizeBytes={}",
                    bucket, objectKey, zipBytes.length);
        } catch (BusinessException e) {
            logger.warn("上传源码 ZIP 到对象存储失败（仍返回本次压缩包），objectKey={}, err={}",
                    objectKey, e.getMessage());
        }
    }

    private ObjectStorageManager resolveStorageManager() {
        return storageManagerProvider != null ? storageManagerProvider.getIfAvailable() : null;
    }

    private String resolveBucket() {
        if (properties == null || properties.getMinio() == null) {
            return null;
        }
        String bucket = properties.getMinio().getBucket();
        return (bucket != null && !bucket.isBlank()) ? bucket : null;
    }

    private static String buildZipObjectKey(Long userId, Long siteId, int version) {
        return SiteConstant.ZIP_OBJECT_KEY_PREFIX + userId + "/" + siteId + "/"
                + SiteConstant.VERSION_PREFIX + version + SiteConstant.ZIP_OBJECT_KEY_SUFFIX;
    }

    private static String buildZipFilename(SiteVO site, Long siteId, int version) {
        String rawTitle = (site != null && site.getTitle() != null) ? site.getTitle().trim() : "";
        String replaced = INVALID_FILENAME_CHARS_PATTERN.matcher(rawTitle).replaceAll("-");
        String collapsed = MULTI_HYPHEN_PATTERN.matcher(replaced).replaceAll("-");
        String sanitized = EDGE_HYPHEN_PATTERN.matcher(collapsed).replaceAll("");
        if (sanitized.length() > SiteConstant.MAX_ZIP_FILENAME_BASE_LENGTH) {
            sanitized = sanitized.substring(0, SiteConstant.MAX_ZIP_FILENAME_BASE_LENGTH);
        }
        if (sanitized.isBlank()) {
            sanitized = SiteConstant.DEFAULT_ZIP_BASE_PREFIX + siteId;
        }
        return sanitized + "-" + SiteConstant.VERSION_PREFIX + version + SiteConstant.ZIP_FILE_EXTENSION;
    }
}
