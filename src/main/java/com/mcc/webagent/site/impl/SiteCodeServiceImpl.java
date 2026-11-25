package com.mcc.webagent.site.impl;

import com.mcc.webagent.common.ApiException;
import com.mcc.webagent.common.constant.SiteConsts;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.site.ArchiveExtractor;
import com.mcc.webagent.site.DistValidator;
import com.mcc.webagent.site.ObjectStoragePort;
import com.mcc.webagent.site.PublishService;
import com.mcc.webagent.site.SiteCodeService;
import com.mcc.webagent.site.StorageException;
import com.mcc.webagent.site.entity.DeployVersionDO;
import com.mcc.webagent.site.entity.SiteDO;
import com.mcc.webagent.site.vo.FileTreeNodeVO;
import com.mcc.webagent.site.vo.SiteFileContentVO;
import com.mcc.webagent.site.vo.SourceZipVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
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
public class SiteCodeServiceImpl implements SiteCodeService {

    private static final Logger logger = LoggerFactory.getLogger(SiteCodeServiceImpl.class);

    /**
     * 预编译非法文件名字符正则（遵循《Java 开发手册》禁止在方法内动态编译正则）。
     */
    private static final Pattern INVALID_FILENAME_CHARS_PATTERN = Pattern.compile("[\\\\/:*?\"<>|\\s]+");

    /**
     * 预编译连续连字符折叠正则。
     */
    private static final Pattern MULTI_HYPHEN_PATTERN = Pattern.compile("-{2,}");

    /**
     * 预编译首尾连字符裁剪正则。
     */
    private static final Pattern EDGE_HYPHEN_PATTERN = Pattern.compile("^-|-$");

    private final PublishService publishService;
    private final ObjectProvider<ObjectStoragePort> storagePortProvider;
    private final WebAgentProperties properties;

    public SiteCodeServiceImpl(PublishService publishService) {
        this(publishService, null, null);
    }

    @Autowired
    public SiteCodeServiceImpl(
            PublishService publishService,
            ObjectProvider<ObjectStoragePort> storagePortProvider,
            WebAgentProperties properties) {
        this.publishService = publishService;
        this.storagePortProvider = storagePortProvider;
        this.properties = properties;
    }

    @Override
    public List<FileTreeNodeVO> listFiles(Long userId, Long siteId, int version) {
        DeployVersionDO dv = requireOwnedDeployVersion(userId, siteId, version);
        Path srcRoot = publishService.ensureLocalVersionDir(userId, siteId, dv, true);
        try {
            return buildTree(srcRoot, srcRoot);
        } catch (IOException e) {
            throw new IllegalStateException("读取站点源码树失败，siteId=" + siteId + ", version=" + version, e);
        }
    }

    @Override
    public SiteFileContentVO readFile(Long userId, Long siteId, int version, String rawPath) {
        String normalizedPath = validateAndNormalizeRelativePath(rawPath);
        DeployVersionDO dv = requireOwnedDeployVersion(userId, siteId, version);
        Path srcRoot = publishService.ensureLocalVersionDir(userId, siteId, dv, true);
        return readFileFromRoot(srcRoot, normalizedPath);
    }

    @Override
    public SourceZipVO downloadSourceZip(Long userId, Long siteId, int version) {
        validatePositiveVersion(version);
        SiteDO site = publishService.requireSiteOwned(userId, siteId);
        DeployVersionDO dv = requireDeployVersion(siteId, version);

        String filename = buildZipFilename(site, siteId, version);
        String objectKey = buildZipObjectKey(userId, siteId, version);

        Optional<byte[]> cachedZip = tryReadCachedZip(objectKey);
        if (cachedZip.isPresent()) {
            return new SourceZipVO(filename, cachedZip.get());
        }

        Path srcRoot = publishService.ensureLocalVersionDir(userId, siteId, dv, true);
        String rootFolder = "site-" + siteId + "-" + SiteConsts.VERSION_PREFIX + version;
        byte[] zipBytes = packSourceZip(srcRoot, rootFolder, siteId, version);
        tryUploadZipCache(objectKey, zipBytes);
        return new SourceZipVO(filename, zipBytes);
    }

    @Override
    public SiteFileContentVO readFileFromRoot(Path srcRoot, String rawPath) {
        String normalizedPath = validateAndNormalizeRelativePath(rawPath);
        try {
            Path canonicalRoot = srcRoot.toRealPath();
            Path target = canonicalRoot.resolve(normalizedPath).normalize();
            if (!target.startsWith(canonicalRoot)) {
                throw ApiException.forbidden("路径超出源码根目录");
            }
            if (!Files.exists(target)) {
                throw ApiException.notFound("文件不存在：" + normalizedPath);
            }
            if (Files.isSymbolicLink(target)) {
                throw ApiException.forbidden("禁止访问软链接文件");
            }
            Path realTarget = target.toRealPath();
            if (!realTarget.startsWith(canonicalRoot)) {
                throw ApiException.forbidden("解析后的真实路径超出源码根目录");
            }
            if (Files.isDirectory(realTarget)) {
                throw ApiException.badRequest("目标路径为目录，非文本文件");
            }
            if (Files.size(realTarget) > SiteConsts.MAX_CODE_READ_BYTES) {
                throw ApiException.badRequest("文件体积超过可读取上限");
            }
            String content = Files.readString(realTarget, StandardCharsets.UTF_8);
            return new SiteFileContentVO(normalizedPath, content);
        } catch (ApiException e) {
            throw e;
        } catch (IOException e) {
            throw new IllegalStateException("读取源码文件失败：" + normalizedPath, e);
        }
    }

    /**
     * 递归构建目录优先、按名称排序的文件树。
     *
     * @param root       源码根目录
     * @param currentDir 当前遍历目录
     * @return 文件树节点列表
     * @throws IOException 读取目录失败时抛出
     */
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
            if (DistValidator.isForbiddenDotEnv(relPath)) {
                continue;
            }
            if (Files.isDirectory(child)) {
                if (SiteConsts.EXCLUDED_SOURCE_DIRS.contains(name)) {
                    continue;
                }
                List<FileTreeNodeVO> subChildren = buildTree(root, child);
                dirs.add(new FileTreeNodeVO(name, relPath, SiteConsts.NODE_TYPE_DIRECTORY, null, subChildren));
            } else if (Files.isRegularFile(child)) {
                files.add(new FileTreeNodeVO(name, relPath, SiteConsts.NODE_TYPE_FILE, Files.size(child), null));
            }
        }

        dirs.sort(Comparator.comparing(FileTreeNodeVO::getName, String.CASE_INSENSITIVE_ORDER));
        files.sort(Comparator.comparing(FileTreeNodeVO::getName, String.CASE_INSENSITIVE_ORDER));

        List<FileTreeNodeVO> merged = new ArrayList<>(dirs.size() + files.size());
        merged.addAll(dirs);
        merged.addAll(files);
        return merged;
    }

    /**
     * 校验并规范化相对源码路径，拒绝绝对路径、空字节、反斜杠、编码穿越、{@code ..} 及敏感目录。
     *
     * @param rawPath 客户端传入的路径参数
     * @return 规范化后的安全相对路径
     */
    public static String validateAndNormalizeRelativePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw ApiException.badRequest("文件路径不能为空");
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
            throw ApiException.badRequest("非法文件路径");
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
                throw ApiException.forbidden("禁止路径穿越访问");
            }
            clean.add(seg);
        }
        if (clean.isEmpty()) {
            throw ApiException.badRequest("文件路径为空");
        }
        if (SiteConsts.EXCLUDED_SOURCE_DIRS.contains(clean.get(0))) {
            throw ApiException.forbidden("禁止访问目录：" + clean.get(0));
        }
        String normalized = String.join("/", clean);
        if (DistValidator.isForbiddenDotEnv(normalized)) {
            throw ApiException.forbidden("禁止访问 .env 敏感文件");
        }
        return normalized;
    }

    private DeployVersionDO requireOwnedDeployVersion(Long userId, Long siteId, int version) {
        validatePositiveVersion(version);
        publishService.requireSiteOwned(userId, siteId);
        return requireDeployVersion(siteId, version);
    }

    private DeployVersionDO requireDeployVersion(Long siteId, int version) {
        DeployVersionDO dv = publishService.findDeployVersion(siteId, version);
        if (dv == null) {
            throw ApiException.notFound("版本 v" + version + " 不存在");
        }
        return dv;
    }

    private static void validatePositiveVersion(int version) {
        if (version <= 0) {
            throw ApiException.badRequest("版本号必须为正整数");
        }
    }

    private byte[] packSourceZip(Path srcRoot, String rootFolder, Long siteId, int version) {
        try {
            return ArchiveExtractor.packDirectoryToZip(srcRoot, rootFolder);
        } catch (IOException e) {
            throw new IllegalStateException(
                    "打包 Vue 项目源码失败，siteId=" + siteId + ", version=" + version, e);
        }
    }

    private Optional<byte[]> tryReadCachedZip(String objectKey) {
        ObjectStoragePort storagePort = resolveStoragePort();
        String bucket = resolveBucket();
        if (storagePort == null || bucket == null) {
            return Optional.empty();
        }
        try {
            if (!storagePort.exists(bucket, objectKey)) {
                return Optional.empty();
            }
            try (InputStream in = storagePort.getObject(bucket, objectKey)) {
                return Optional.of(in.readAllBytes());
            }
        } catch (StorageException | IOException e) {
            logger.warn("读取对象存储缓存源码 ZIP 失败，回退重新打包，objectKey={}, err={}",
                    objectKey, e.getMessage());
            return Optional.empty();
        }
    }

    private void tryUploadZipCache(String objectKey, byte[] zipBytes) {
        ObjectStoragePort storagePort = resolveStoragePort();
        String bucket = resolveBucket();
        if (storagePort == null || bucket == null) {
            return;
        }
        try {
            storagePort.ensureBucket(bucket);
            storagePort.putBytes(bucket, objectKey, zipBytes, SiteConsts.ZIP_CONTENT_TYPE);
            logger.info("已上传 Vue 源码 ZIP 到对象存储，bucket={}, objectKey={}, sizeBytes={}",
                    bucket, objectKey, zipBytes.length);
        } catch (StorageException e) {
            logger.warn("上传源码 ZIP 到对象存储失败（仍返回本次压缩包），objectKey={}, err={}",
                    objectKey, e.getMessage());
        }
    }

    private ObjectStoragePort resolveStoragePort() {
        return storagePortProvider != null ? storagePortProvider.getIfAvailable() : null;
    }

    private String resolveBucket() {
        if (properties == null || properties.getMinio() == null) {
            return null;
        }
        String bucket = properties.getMinio().getBucket();
        return (bucket != null && !bucket.isBlank()) ? bucket : null;
    }

    private static String buildZipObjectKey(Long userId, Long siteId, int version) {
        return SiteConsts.ZIP_OBJECT_KEY_PREFIX + userId + "/" + siteId + "/"
                + SiteConsts.VERSION_PREFIX + version + SiteConsts.ZIP_OBJECT_KEY_SUFFIX;
    }

    private static String buildZipFilename(SiteDO site, Long siteId, int version) {
        String rawTitle = (site != null && site.getTitle() != null) ? site.getTitle().trim() : "";
        String replaced = INVALID_FILENAME_CHARS_PATTERN.matcher(rawTitle).replaceAll("-");
        String collapsed = MULTI_HYPHEN_PATTERN.matcher(replaced).replaceAll("-");
        String sanitized = EDGE_HYPHEN_PATTERN.matcher(collapsed).replaceAll("");
        if (sanitized.length() > SiteConsts.MAX_ZIP_FILENAME_BASE_LENGTH) {
            sanitized = sanitized.substring(0, SiteConsts.MAX_ZIP_FILENAME_BASE_LENGTH);
        }
        if (sanitized.isBlank()) {
            sanitized = SiteConsts.DEFAULT_ZIP_BASE_PREFIX + siteId;
        }
        return sanitized + "-" + SiteConsts.VERSION_PREFIX + version + SiteConsts.ZIP_FILE_EXTENSION;
    }
}
