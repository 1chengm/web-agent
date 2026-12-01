package com.mcc.webagent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.mcc.webagent.common.constant.SiteConstant;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.DeployVersionStatusEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.SiteStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.ArchiveExtractorUtils;
import com.mcc.webagent.common.util.SitePathUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.mapper.ArtifactMapper;
import com.mcc.webagent.mapper.DeployVersionMapper;
import com.mcc.webagent.mapper.SiteMapper;
import com.mcc.webagent.model.dto.DistValidationDTO;
import com.mcc.webagent.model.dto.StagePreviewDTO;
import com.mcc.webagent.model.dto.StagePreviewResultDTO;
import com.mcc.webagent.model.param.SiteVersionParam;
import com.mcc.webagent.model.param.VersionDirParam;
import com.mcc.webagent.model.po.ArtifactPO;
import com.mcc.webagent.model.po.DeployVersionPO;
import com.mcc.webagent.model.po.SitePO;
import com.mcc.webagent.model.vo.PublishResultVO;
import com.mcc.webagent.service.PublishService;
import com.mcc.webagent.strategy.site.SiteLinkStrategy;
import lombok.RequiredArgsConstructor;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * {@link PublishService} 默认实现：内聚静态产物安全与路径校验、MinIO 归档、
 * 不可变目录解包、原子 {@code current} 切换及本地热缓存按配额异步清理。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Service
@RequiredArgsConstructor
public class PublishServiceImpl implements PublishService {

    private static final Logger logger = LoggerFactory.getLogger(PublishServiceImpl.class);
    private static final int SHORT_HASH_LENGTH = 12;
    private static final Pattern VERSION_DIR_PATTERN = Pattern.compile("^v([0-9]+)(-src)?$");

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

    private final WebAgentProperties properties;
    private final SiteLinkStrategy siteLinkStrategy;
    private final ObjectProvider<ObjectStorageManager> objectStorageManagerProvider;
    private final SiteMapper siteMapper;
    private final ArtifactMapper artifactMapper;
    private final DeployVersionMapper deployVersionMapper;
    @Qualifier("turnExecutor")
    private final ExecutorService turnExecutor;

    @Override
    public DistValidationDTO validateDistArchive(byte[] distTarGz) {
        if (distTarGz == null || distTarGz.length == 0) {
            return new DistValidationDTO(false, 0, 0L, "", List.of("dist 归档为空"));
        }

        int maxFiles = resolveMaxFiles();
        long maxBytes = resolveMaxBytes();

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
                String normalized = ArchiveExtractorUtils.normalizeArchivePath(entry.getName());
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
                if (ArchiveExtractorUtils.isForbiddenDotEnv(normalized)) {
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
                if (SiteConstant.INDEX_HTML.equals(normalized)) {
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
        return new DistValidationDTO(errors.isEmpty(), fileCount, totalBytes, hash, List.copyOf(errors));
    }

    @Override
    public StagePreviewResultDTO stagePreview(StagePreviewDTO dto) {
        DistValidationDTO validation = validateDistArchive(dto.getDistTarGz());
        if (!validation.isValid()) {
            throw BusinessException.of(
                    ErrorCodeEnum.SITE_DIST_INVALID,
                    String.join("; ", validation.getErrors()),
                    validation.getErrors());
        }

        Long userId = dto.getUserId();
        Long siteId = dto.getSiteId();
        Long conversationId = dto.getConversationId();
        Long turnId = dto.getTurnId();
        byte[] distTarGz = dto.getDistTarGz();
        byte[] srcTarGz = dto.getSrcTarGz();

        SitePO sitePO = requireSiteOwned(userId, siteId);
        int nextVersion = resolveNextVersion(siteId);
        String resolvedTitle = resolveTitle(dto.getTitle(), sitePO.getTitle());
        String previewUrl = SitePathUtils.previewUrl(properties.getSite(), userId, siteId, nextVersion);

        String distSha = sha256Hex(distTarGz);
        String srcSha = hasBytes(srcTarGz) ? sha256Hex(srcTarGz) : "";
        String bucket = properties.getMinio().getBucket();
        String distKey = buildArchiveKey(userId, siteId, nextVersion, "dist", distSha);
        String srcKey = buildArchiveKey(userId, siteId, nextVersion, "src", srcSha);

        boolean uploadedDist = uploadIfConfigured(bucket, distKey, distTarGz);
        boolean uploadedSrc = hasBytes(srcTarGz) && uploadIfConfigured(bucket, srcKey, srcTarGz);

        unpackVersionDirectories(userId, siteId, nextVersion, distTarGz, srcTarGz);

        OffsetDateTime now = OffsetDateTime.now();
        ArtifactPO distArtifact = insertDistArtifact(
                userId, siteId, conversationId, turnId, nextVersion, resolvedTitle, previewUrl,
                validation, distTarGz.length, distSha, uploadedDist ? bucket : null, uploadedDist ? distKey : null, now);
        Long srcArtifactId = hasBytes(srcTarGz)
                ? insertSrcArtifact(userId, siteId, conversationId, turnId, nextVersion, resolvedTitle,
                srcTarGz.length, srcSha, uploadedSrc ? bucket : null, uploadedSrc ? srcKey : null, now)
                : null;

        insertDeployVersion(siteId, userId, turnId, nextVersion, validation, distArtifact.getId(), srcArtifactId, now);
        updateSiteAfterBuild(sitePO, resolvedTitle, nextVersion, now);
        scheduleLocalCacheCleanup(userId, siteId, sitePO.getCurrentVersion());

        return new StagePreviewResultDTO(
                siteId, nextVersion, distArtifact.getId(), srcArtifactId, resolvedTitle,
                previewUrl, validation.getContentHash(), validation.getFileCount(), validation.getTotalBytes());
    }

    @Override
    public PublishResultVO publish(SiteVersionParam param) {
        SitePO sitePO = requireSiteOwned(param.getUserId(), param.getSiteId());
        Integer targetVersion = param.getVersion() != null ? param.getVersion() : sitePO.getPreviewVersion();
        if (targetVersion == null || targetVersion <= 0) {
            throw BusinessException.badRequest("暂无可发布的有效版本");
        }
        return switchPublishedVersion(sitePO, targetVersion, DeployVersionStatusEnum.PREVIEW);
    }

    @Override
    public PublishResultVO rollback(SiteVersionParam param) {
        Integer targetVersion = param.getVersion();
        if (targetVersion == null || targetVersion <= 0) {
            throw BusinessException.badRequest("回滚目标版本号必须为正整数");
        }
        SitePO sitePO = requireSiteOwned(param.getUserId(), param.getSiteId());
        return switchPublishedVersion(sitePO, targetVersion, DeployVersionStatusEnum.ROLLED_BACK);
    }

    @Override
    public Path ensureLocalVersionDir(VersionDirParam param) {
        if (param == null || param.getVersion() == null || param.getVersion() <= 0) {
            throw BusinessException.badRequest("版本号必须为正整数");
        }
        requireSiteOwned(param.getUserId(), param.getSiteId());
        DeployVersionPO dv = findDeployVersion(param.getSiteId(), param.getVersion());
        if (dv == null) {
            throw BusinessException.notFound("版本 v" + param.getVersion() + " 不存在");
        }
        return ensureLocalVersionDirInternal(param.getUserId(), param.getSiteId(), dv, param.isSource());
    }

    private Path ensureLocalVersionDirInternal(Long userId, Long siteId, DeployVersionPO dv, boolean isSource) {
        Path targetDir = isSource
                ? SitePathUtils.versionSrcDir(properties.getSite(), userId, siteId, dv.getVersion())
                : SitePathUtils.versionDistDir(properties.getSite(), userId, siteId, dv.getVersion());

        if (Files.isDirectory(targetDir) && (isSource || Files.isRegularFile(targetDir.resolve(SiteConstant.INDEX_HTML)))) {
            return targetDir;
        }

        ObjectStorageManager storageManager = resolveStorageManager();
        Long artifactId = isSource ? dv.getSrcArtifactId() : dv.getArtifactId();
        if (artifactId == null || storageManager == null) {
            throw BusinessException.notFound("版本 v" + dv.getVersion() + " 本地文件不存在且无法回源");
        }

        ArtifactPO artifact = artifactMapper.selectById(artifactId);
        if (artifact == null || artifact.getBucket() == null || artifact.getObjectKey() == null) {
            throw BusinessException.notFound("未找到版本 v" + dv.getVersion() + " 的归档对象");
        }

        int maxFiles = resolveMaxFiles();
        long maxBytes = resolveMaxBytes();
        try (InputStream in = storageManager.getObject(artifact.getBucket(), artifact.getObjectKey())) {
            ArchiveExtractorUtils.extractTarGzAtomically(
                    in, targetDir, isSource, isSource ? maxFiles * 2 : maxFiles, maxBytes);
            return targetDir;
        } catch (IOException e) {
            throw new IllegalStateException("从 MinIO 回补版本 v" + dv.getVersion() + " 失败", e);
        }
    }

    private SitePO requireSiteOwned(Long userId, Long siteId) {
        SitePO sitePO = siteMapper.selectById(siteId);
        if (sitePO == null) {
            throw BusinessException.notFound("站点不存在：" + siteId);
        }
        if (!Objects.equals(userId, sitePO.getUserId())) {
            throw BusinessException.forbidden("无权访问站点：" + siteId);
        }
        return sitePO;
    }

    private DeployVersionPO findDeployVersion(Long siteId, int version) {
        return deployVersionMapper.selectOne(
                new LambdaQueryWrapper<DeployVersionPO>()
                        .eq(DeployVersionPO::getSiteId, siteId)
                        .eq(DeployVersionPO::getVersion, version));
    }

    private PublishResultVO switchPublishedVersion(
            SitePO sitePO,
            int targetVersion,
            DeployVersionStatusEnum previousActiveNextStatus) {

        DeployVersionPO dv = findDeployVersion(sitePO.getId(), targetVersion);
        if (dv == null) {
            throw BusinessException.notFound("版本 v" + targetVersion + " 不存在");
        }
        if (!DeployVersionStatusEnum.isPublishableStatus(dv.getStatus())) {
            throw BusinessException.badRequest("版本 v" + targetVersion + " 当前状态不可发布");
        }

        ensureLocalVersionDirInternal(sitePO.getUserId(), sitePO.getId(), dv, false);

        Path siteDir = SitePathUtils.siteDir(properties.getSite(), sitePO.getUserId(), sitePO.getId());
        try {
            siteLinkStrategy.switchCurrent(siteDir, targetVersion);
        } catch (IOException e) {
            throw new IllegalStateException("原子切换 current 至 v" + targetVersion + " 失败", e);
        }

        OffsetDateTime now = OffsetDateTime.now();
        deployVersionMapper.update(
                null,
                new LambdaUpdateWrapper<DeployVersionPO>()
                        .eq(DeployVersionPO::getSiteId, sitePO.getId())
                        .eq(DeployVersionPO::getStatus, DeployVersionStatusEnum.ACTIVE.getCode())
                        .ne(DeployVersionPO::getVersion, targetVersion)
                        .set(DeployVersionPO::getStatus, previousActiveNextStatus.getCode()));

        dv.setStatus(DeployVersionStatusEnum.ACTIVE.getCode());
        dv.setActivatedAt(now);
        deployVersionMapper.updateById(dv);

        sitePO.setCurrentVersion(targetVersion);
        sitePO.setUpdatedAt(now);
        siteMapper.updateById(sitePO);

        return new PublishResultVO(
                sitePO.getId(),
                targetVersion,
                SitePathUtils.publishUrl(properties.getSite(), sitePO.getUserId(), sitePO.getId()));
    }

    private boolean uploadIfConfigured(String bucket, String objectKey, byte[] data) {
        ObjectStorageManager storageManager = resolveStorageManager();
        if (storageManager == null) {
            logger.warn("未配置 ObjectStorageManager，跳过 MinIO 归档上传：{}", objectKey);
            return false;
        }
        storageManager.ensureBucket(bucket);
        storageManager.putBytes(bucket, objectKey, data, SiteConstant.GZIP_CONTENT_TYPE);
        return true;
    }

    private ObjectStorageManager resolveStorageManager() {
        return objectStorageManagerProvider != null ? objectStorageManagerProvider.getIfAvailable() : null;
    }

    private void unpackVersionDirectories(
            Long userId,
            Long siteId,
            int version,
            byte[] distTarGz,
            byte[] srcTarGz) {
        int maxFiles = resolveMaxFiles();
        long maxBytes = resolveMaxBytes();
        Path distDir = SitePathUtils.versionDistDir(properties.getSite(), userId, siteId, version);
        Path srcDir = SitePathUtils.versionSrcDir(properties.getSite(), userId, siteId, version);
        try {
            ArchiveExtractorUtils.extractTarGzAtomically(distTarGz, distDir, false, maxFiles, maxBytes);
            if (hasBytes(srcTarGz)) {
                ArchiveExtractorUtils.extractTarGzAtomically(srcTarGz, srcDir, true, maxFiles * 2, maxBytes);
            } else {
                Files.createDirectories(srcDir);
            }
        } catch (IOException e) {
            throw new IllegalStateException("解包站点预览目录失败：" + e.getMessage(), e);
        }
    }

    private ArtifactPO insertDistArtifact(
            Long userId, Long siteId, Long conversationId, Long turnId, int version,
            String title, String previewUrl, DistValidationDTO validation,
            long archiveLen, String sha, String bucket, String objectKey, OffsetDateTime now) {
        Map<String, Object> meta = new LinkedHashMap<>(8);
        meta.put("siteId", siteId);
        meta.put("version", version);
        meta.put("canPublish", Boolean.TRUE);
        meta.put("previewUrl", previewUrl);
        meta.put("fileCount", validation.getFileCount());
        meta.put("contentHash", validation.getContentHash());

        ArtifactPO artifact = new ArtifactPO();
        artifact.setUserId(userId);
        artifact.setConversationId(conversationId);
        artifact.setTurnId(turnId);
        artifact.setSiteId(siteId);
        artifact.setKind(ArtifactKindEnum.SITE_DIST.getCode());
        artifact.setStatus(ArtifactStatusEnum.READY.getDbCode());
        artifact.setTitle(title);
        artifact.setBucket(bucket);
        artifact.setObjectKey(objectKey);
        artifact.setFilename("dist-v" + version + ".tar.gz");
        artifact.setContentType(SiteConstant.GZIP_CONTENT_TYPE);
        artifact.setSizeBytes(archiveLen);
        artifact.setSha256(sha);
        artifact.setMeta(meta);
        artifact.setCreatedAt(now);
        artifactMapper.insert(artifact);
        return artifact;
    }

    private Long insertSrcArtifact(
            Long userId, Long siteId, Long conversationId, Long turnId, int version,
            String title, long archiveLen, String sha, String bucket, String objectKey, OffsetDateTime now) {
        Map<String, Object> meta = new LinkedHashMap<>(4);
        meta.put("siteId", siteId);
        meta.put("version", version);

        ArtifactPO artifact = new ArtifactPO();
        artifact.setUserId(userId);
        artifact.setConversationId(conversationId);
        artifact.setTurnId(turnId);
        artifact.setSiteId(siteId);
        artifact.setKind(ArtifactKindEnum.SITE_SRC.getCode());
        artifact.setStatus(ArtifactStatusEnum.READY.getDbCode());
        artifact.setTitle(title);
        artifact.setBucket(bucket);
        artifact.setObjectKey(objectKey);
        artifact.setFilename("src-v" + version + ".tar.gz");
        artifact.setContentType(SiteConstant.GZIP_CONTENT_TYPE);
        artifact.setSizeBytes(archiveLen);
        artifact.setSha256(sha);
        artifact.setMeta(meta);
        artifact.setCreatedAt(now);
        artifactMapper.insert(artifact);
        return artifact.getId();
    }

    private void insertDeployVersion(
            Long siteId, Long userId, Long turnId, int version,
            DistValidationDTO validation, Long distArtifactId, Long srcArtifactId, OffsetDateTime now) {
        DeployVersionPO dv = new DeployVersionPO();
        dv.setSiteId(siteId);
        dv.setUserId(userId);
        dv.setTurnId(turnId);
        dv.setVersion(version);
        dv.setContentHash(validation.getContentHash());
        dv.setStatus(DeployVersionStatusEnum.PREVIEW.getCode());
        dv.setFileCount(validation.getFileCount());
        dv.setSizeBytes(validation.getTotalBytes());
        dv.setArtifactId(distArtifactId);
        dv.setSrcArtifactId(srcArtifactId);
        dv.setCreatedAt(now);
        deployVersionMapper.insert(dv);
    }

    private void updateSiteAfterBuild(SitePO sitePO, String title, int nextVersion, OffsetDateTime now) {
        sitePO.setTitle(title);
        sitePO.setPreviewVersion(nextVersion);
        sitePO.setStatus(SiteStatusEnum.READY.getCode());
        sitePO.setLastBuildAt(now);
        sitePO.setUpdatedAt(now);
        siteMapper.updateById(sitePO);
    }

    private int resolveNextVersion(Long siteId) {
        List<DeployVersionPO> latest = deployVersionMapper.selectList(
                new LambdaQueryWrapper<DeployVersionPO>()
                        .select(DeployVersionPO::getVersion)
                        .eq(DeployVersionPO::getSiteId, siteId)
                        .orderByDesc(DeployVersionPO::getVersion)
                        .last("LIMIT 1"));
        if (latest.isEmpty() || latest.get(0).getVersion() == null) {
            return 1;
        }
        return latest.get(0).getVersion() + 1;
    }

    private void scheduleLocalCacheCleanup(Long userId, Long siteId, Integer currentVersion) {
        int maxKeep = properties.getSite().getMaxLocalVersions();
        if (maxKeep <= 0 || turnExecutor == null) {
            return;
        }
        turnExecutor.submit(() -> {
            try {
                evictOldLocalVersions(userId, siteId, currentVersion, maxKeep);
            } catch (Exception e) {
                logger.warn("本地热缓存回收失败，siteId={}, error={}", siteId, e.getMessage());
            }
        });
    }

    private void evictOldLocalVersions(Long userId, Long siteId, Integer currentVersion, int maxKeep) throws IOException {
        Path siteDir = SitePathUtils.siteDir(properties.getSite(), userId, siteId);
        if (!Files.isDirectory(siteDir)) {
            return;
        }
        Set<Integer> versionsPresent = new HashSet<>(16);
        try (Stream<Path> entries = Files.list(siteDir)) {
            for (Path entry : entries.toList()) {
                Matcher m = VERSION_DIR_PATTERN.matcher(entry.getFileName().toString());
                if (m.matches()) {
                    versionsPresent.add(Integer.parseInt(m.group(1)));
                }
            }
        }
        if (versionsPresent.size() <= maxKeep) {
            return;
        }
        List<Integer> sortedDesc = versionsPresent.stream().sorted(Comparator.reverseOrder()).toList();
        Set<Integer> keep = new HashSet<>(sortedDesc.subList(0, maxKeep));
        if (currentVersion != null) {
            keep.add(currentVersion);
        }
        for (Integer v : sortedDesc) {
            if (!keep.contains(v)) {
                ArchiveExtractorUtils.deleteRecursively(siteDir.resolve(SiteConstant.VERSION_PREFIX + v));
                ArchiveExtractorUtils.deleteRecursively(
                        siteDir.resolve(SiteConstant.VERSION_PREFIX + v + SiteConstant.SRC_DIR_SUFFIX));
            }
        }
    }

    private int resolveMaxFiles() {
        return properties.getSite().getMaxFiles() > 0 ? properties.getSite().getMaxFiles() : SiteConstant.DEFAULT_MAX_FILES;
    }

    private long resolveMaxBytes() {
        return properties.getSite().getMaxTotalBytes() > 0
                ? properties.getSite().getMaxTotalBytes()
                : SiteConstant.DEFAULT_MAX_TOTAL_BYTES;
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

    private static String resolveTitle(String inputTitle, String existingTitle) {
        String candidate = (inputTitle != null && !inputTitle.isBlank())
                ? inputTitle.trim()
                : (existingTitle != null && !existingTitle.isBlank() ? existingTitle : SiteConstant.DEFAULT_SITE_TITLE);
        return candidate.length() > SiteConstant.MAX_SITE_TITLE_LENGTH
                ? candidate.substring(0, SiteConstant.MAX_SITE_TITLE_LENGTH)
                : candidate;
    }

    private static String buildArchiveKey(Long userId, Long siteId, int version, String kind, String sha) {
        String shortSha = (sha == null || sha.isEmpty())
                ? "empty"
                : (sha.length() <= SHORT_HASH_LENGTH ? sha : sha.substring(0, SHORT_HASH_LENGTH));
        return SiteConstant.SITES_DIR_NAME + "/" + userId + "/" + siteId + "/"
                + SiteConstant.VERSION_PREFIX + version + "/" + kind + "-" + shortSha + ".tar.gz";
    }

    private static boolean hasBytes(byte[] data) {
        return data != null && data.length > 0;
    }

    private static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 算法不可用", e);
        }
    }
}
