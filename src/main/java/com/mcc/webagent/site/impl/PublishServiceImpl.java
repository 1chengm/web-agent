package com.mcc.webagent.site.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.mcc.webagent.common.ApiException;
import com.mcc.webagent.common.constant.SiteConsts;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.DeployVersionStatusEnum;
import com.mcc.webagent.common.enums.SiteStatusEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.site.ArchiveExtractor;
import com.mcc.webagent.site.DistValidationException;
import com.mcc.webagent.site.DistValidator;
import com.mcc.webagent.site.ObjectStoragePort;
import com.mcc.webagent.site.PublishService;
import com.mcc.webagent.site.SiteLinkStrategy;
import com.mcc.webagent.site.SiteUrlBuilder;
import com.mcc.webagent.site.entity.ArtifactDO;
import com.mcc.webagent.site.entity.DeployVersionDO;
import com.mcc.webagent.site.entity.SiteDO;
import com.mcc.webagent.site.mapper.ArtifactMapper;
import com.mcc.webagent.site.mapper.DeployVersionMapper;
import com.mcc.webagent.site.mapper.SiteMapper;
import com.mcc.webagent.site.vo.PublishResultVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * {@link PublishService} 默认实现：完成产物校验、MinIO 归档、不可变目录解包、
 * 原子 {@code current} 切换及本地热缓存按配额异步清理。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Service
public class PublishServiceImpl implements PublishService {

    private static final Logger logger = LoggerFactory.getLogger(PublishServiceImpl.class);
    private static final int SHORT_HASH_LENGTH = 12;
    private static final Pattern VERSION_DIR_PATTERN = Pattern.compile("^v([0-9]+)(-src)?$");

    private final WebAgentProperties properties;
    private final DistValidator distValidator;
    private final SiteLinkStrategy siteLinkStrategy;
    private final SiteUrlBuilder urlBuilder;
    private final ObjectStoragePort objectStoragePort;
    private final SiteMapper siteMapper;
    private final ArtifactMapper artifactMapper;
    private final DeployVersionMapper deployVersionMapper;
    private final ExecutorService asyncExecutor;

    @Autowired
    public PublishServiceImpl(
            WebAgentProperties properties,
            DistValidator distValidator,
            SiteLinkStrategy siteLinkStrategy,
            SiteUrlBuilder urlBuilder,
            ObjectProvider<ObjectStoragePort> objectStoragePortProvider,
            ObjectProvider<SiteMapper> siteMapperProvider,
            ObjectProvider<ArtifactMapper> artifactMapperProvider,
            ObjectProvider<DeployVersionMapper> deployVersionMapperProvider,
            @Qualifier("turnExecutor") ExecutorService asyncExecutor) {
        this(
                properties,
                distValidator,
                siteLinkStrategy,
                urlBuilder,
                objectStoragePortProvider.getIfAvailable(),
                siteMapperProvider.getIfAvailable(),
                artifactMapperProvider.getIfAvailable(),
                deployVersionMapperProvider.getIfAvailable(),
                asyncExecutor);
    }

    public PublishServiceImpl(
            WebAgentProperties properties,
            DistValidator distValidator,
            SiteLinkStrategy siteLinkStrategy,
            SiteUrlBuilder urlBuilder,
            ObjectStoragePort objectStoragePort,
            SiteMapper siteMapper,
            ArtifactMapper artifactMapper,
            DeployVersionMapper deployVersionMapper,
            ExecutorService asyncExecutor) {
        this.properties = properties;
        this.distValidator = distValidator;
        this.siteLinkStrategy = siteLinkStrategy;
        this.urlBuilder = urlBuilder;
        this.objectStoragePort = objectStoragePort;
        this.siteMapper = siteMapper;
        this.artifactMapper = artifactMapper;
        this.deployVersionMapper = deployVersionMapper;
        this.asyncExecutor = asyncExecutor;
    }

    @Override
    public StagePreviewResult stagePreview(
            Long userId,
            Long siteId,
            Long conversationId,
            Long turnId,
            String title,
            byte[] distTarGz,
            byte[] srcTarGz) {

        DistValidator.ValidationResult validation = distValidator.validate(distTarGz);
        if (!validation.valid()) {
            throw new DistValidationException(validation.errors());
        }

        SiteDO siteDO = requireSiteOwned(userId, siteId);
        int nextVersion = resolveNextVersion(siteId);
        String resolvedTitle = resolveTitle(title, siteDO.getTitle());
        String previewUrl = urlBuilder.previewUrl(userId, siteId, nextVersion);

        String distSha = sha256Hex(distTarGz);
        String srcSha = hasBytes(srcTarGz) ? sha256Hex(srcTarGz) : "";
        String bucket = properties.getMinio().getBucket();
        String distKey = buildArchiveKey(userId, siteId, nextVersion, "dist", distSha);
        String srcKey = buildArchiveKey(userId, siteId, nextVersion, "src", srcSha);

        boolean uploadedDist = uploadIfConfigured(bucket, distKey, distTarGz);
        boolean uploadedSrc = hasBytes(srcTarGz) && uploadIfConfigured(bucket, srcKey, srcTarGz);

        unpackVersionDirectories(userId, siteId, nextVersion, distTarGz, srcTarGz);

        OffsetDateTime now = OffsetDateTime.now();
        ArtifactDO distArtifact = insertDistArtifact(
                userId, siteId, conversationId, turnId, nextVersion, resolvedTitle, previewUrl,
                validation, distTarGz.length, distSha, uploadedDist ? bucket : null, uploadedDist ? distKey : null, now);
        Long srcArtifactId = hasBytes(srcTarGz)
                ? insertSrcArtifact(userId, siteId, conversationId, turnId, nextVersion, resolvedTitle,
                srcTarGz.length, srcSha, uploadedSrc ? bucket : null, uploadedSrc ? srcKey : null, now)
                : null;

        insertDeployVersion(siteId, userId, turnId, nextVersion, validation, distArtifact.getId(), srcArtifactId, now);
        updateSiteAfterBuild(siteDO, resolvedTitle, nextVersion, now);
        scheduleLocalCacheCleanup(userId, siteId, siteDO.getCurrentVersion());

        return new StagePreviewResult(
                siteId, nextVersion, distArtifact.getId(), srcArtifactId, resolvedTitle,
                previewUrl, validation.contentHash(), validation.fileCount(), validation.totalBytes());
    }

    @Override
    public PublishResultVO publish(Long userId, Long siteId, Integer requestedVersion) {
        SiteDO siteDO = requireSiteOwned(userId, siteId);
        Integer targetVersion = requestedVersion != null ? requestedVersion : siteDO.getPreviewVersion();
        if (targetVersion == null || targetVersion <= 0) {
            throw ApiException.badRequest("暂无可发布的有效版本");
        }
        return switchPublishedVersion(siteDO, targetVersion, DeployVersionStatusEnum.PREVIEW);
    }

    @Override
    public PublishResultVO rollback(Long userId, Long siteId, Integer targetVersion) {
        if (targetVersion == null || targetVersion <= 0) {
            throw ApiException.badRequest("回滚目标版本号必须为正整数");
        }
        SiteDO siteDO = requireSiteOwned(userId, siteId);
        return switchPublishedVersion(siteDO, targetVersion, DeployVersionStatusEnum.ROLLED_BACK);
    }

    @Override
    public Path ensureLocalVersionDir(Long userId, Long siteId, DeployVersionDO dv, boolean isSource) {
        Path targetDir = isSource
                ? urlBuilder.versionSrcDir(userId, siteId, dv.getVersion())
                : urlBuilder.versionDistDir(userId, siteId, dv.getVersion());

        if (Files.isDirectory(targetDir) && (isSource || Files.isRegularFile(targetDir.resolve(SiteConsts.INDEX_HTML)))) {
            return targetDir;
        }

        Long artifactId = isSource ? dv.getSrcArtifactId() : dv.getArtifactId();
        if (artifactId == null || objectStoragePort == null) {
            throw ApiException.notFound("版本 v" + dv.getVersion() + " 本地文件不存在且无法回源");
        }

        ArtifactDO artifact = requireArtifactMapper().selectById(artifactId);
        if (artifact == null || artifact.getBucket() == null || artifact.getObjectKey() == null) {
            throw ApiException.notFound("未找到版本 v" + dv.getVersion() + " 的归档对象");
        }

        int maxFiles = resolveMaxFiles();
        long maxBytes = resolveMaxBytes();
        try (InputStream in = objectStoragePort.getObject(artifact.getBucket(), artifact.getObjectKey())) {
            ArchiveExtractor.extractTarGzAtomically(
                    in, targetDir, isSource, isSource ? maxFiles * 2 : maxFiles, maxBytes);
            return targetDir;
        } catch (IOException e) {
            throw new IllegalStateException("从 MinIO 回补版本 v" + dv.getVersion() + " 失败", e);
        }
    }

    @Override
    public SiteDO requireSiteOwned(Long userId, Long siteId) {
        SiteDO siteDO = requireSiteMapper().selectById(siteId);
        if (siteDO == null) {
            throw ApiException.notFound("站点不存在：" + siteId);
        }
        if (!Objects.equals(userId, siteDO.getUserId())) {
            throw ApiException.forbidden("无权访问站点：" + siteId);
        }
        return siteDO;
    }

    @Override
    public DeployVersionDO findDeployVersion(Long siteId, int version) {
        return requireDeployVersionMapper().selectOne(
                new LambdaQueryWrapper<DeployVersionDO>()
                        .eq(DeployVersionDO::getSiteId, siteId)
                        .eq(DeployVersionDO::getVersion, version));
    }

    private PublishResultVO switchPublishedVersion(
            SiteDO siteDO,
            int targetVersion,
            DeployVersionStatusEnum previousActiveNextStatus) {

        DeployVersionDO dv = findDeployVersion(siteDO.getId(), targetVersion);
        if (dv == null) {
            throw ApiException.notFound("版本 v" + targetVersion + " 不存在");
        }
        if (!DeployVersionStatusEnum.isPublishableStatus(dv.getStatus())) {
            throw ApiException.badRequest("版本 v" + targetVersion + " 当前状态不可发布");
        }

        ensureLocalVersionDir(siteDO.getUserId(), siteDO.getId(), dv, false);

        Path siteDir = urlBuilder.siteDir(siteDO.getUserId(), siteDO.getId());
        try {
            siteLinkStrategy.switchCurrent(siteDir, targetVersion);
        } catch (IOException e) {
            throw new IllegalStateException("原子切换 current 至 v" + targetVersion + " 失败", e);
        }

        OffsetDateTime now = OffsetDateTime.now();
        requireDeployVersionMapper().update(
                null,
                new LambdaUpdateWrapper<DeployVersionDO>()
                        .eq(DeployVersionDO::getSiteId, siteDO.getId())
                        .eq(DeployVersionDO::getStatus, DeployVersionStatusEnum.ACTIVE.getCode())
                        .ne(DeployVersionDO::getVersion, targetVersion)
                        .set(DeployVersionDO::getStatus, previousActiveNextStatus.getCode()));

        dv.setStatus(DeployVersionStatusEnum.ACTIVE.getCode());
        dv.setActivatedAt(now);
        requireDeployVersionMapper().updateById(dv);

        siteDO.setCurrentVersion(targetVersion);
        siteDO.setUpdatedAt(now);
        requireSiteMapper().updateById(siteDO);

        return new PublishResultVO(
                siteDO.getId(),
                targetVersion,
                urlBuilder.publishUrl(siteDO.getUserId(), siteDO.getId()));
    }

    private boolean uploadIfConfigured(String bucket, String objectKey, byte[] data) {
        if (objectStoragePort == null) {
            logger.warn("未配置 ObjectStoragePort，跳过 MinIO 归档上传：{}", objectKey);
            return false;
        }
        objectStoragePort.ensureBucket(bucket);
        objectStoragePort.putBytes(bucket, objectKey, data, SiteConsts.GZIP_CONTENT_TYPE);
        return true;
    }

    private void unpackVersionDirectories(
            Long userId,
            Long siteId,
            int version,
            byte[] distTarGz,
            byte[] srcTarGz) {
        int maxFiles = resolveMaxFiles();
        long maxBytes = resolveMaxBytes();
        Path distDir = urlBuilder.versionDistDir(userId, siteId, version);
        Path srcDir = urlBuilder.versionSrcDir(userId, siteId, version);
        try {
            ArchiveExtractor.extractTarGzAtomically(distTarGz, distDir, false, maxFiles, maxBytes);
            if (hasBytes(srcTarGz)) {
                ArchiveExtractor.extractTarGzAtomically(srcTarGz, srcDir, true, maxFiles * 2, maxBytes);
            } else {
                Files.createDirectories(srcDir);
            }
        } catch (IOException e) {
            throw new IllegalStateException("解包站点预览目录失败：" + e.getMessage(), e);
        }
    }

    private ArtifactDO insertDistArtifact(
            Long userId, Long siteId, Long conversationId, Long turnId, int version,
            String title, String previewUrl, DistValidator.ValidationResult validation,
            long archiveLen, String sha, String bucket, String objectKey, OffsetDateTime now) {
        Map<String, Object> meta = new LinkedHashMap<>(8);
        meta.put("siteId", siteId);
        meta.put("version", version);
        meta.put("canPublish", Boolean.TRUE);
        meta.put("previewUrl", previewUrl);
        meta.put("fileCount", validation.fileCount());
        meta.put("contentHash", validation.contentHash());

        ArtifactDO artifact = new ArtifactDO();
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
        artifact.setContentType(SiteConsts.GZIP_CONTENT_TYPE);
        artifact.setSizeBytes(archiveLen);
        artifact.setSha256(sha);
        artifact.setMeta(meta);
        artifact.setCreatedAt(now);
        requireArtifactMapper().insert(artifact);
        return artifact;
    }

    private Long insertSrcArtifact(
            Long userId, Long siteId, Long conversationId, Long turnId, int version,
            String title, long archiveLen, String sha, String bucket, String objectKey, OffsetDateTime now) {
        Map<String, Object> meta = new LinkedHashMap<>(4);
        meta.put("siteId", siteId);
        meta.put("version", version);

        ArtifactDO artifact = new ArtifactDO();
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
        artifact.setContentType(SiteConsts.GZIP_CONTENT_TYPE);
        artifact.setSizeBytes(archiveLen);
        artifact.setSha256(sha);
        artifact.setMeta(meta);
        artifact.setCreatedAt(now);
        requireArtifactMapper().insert(artifact);
        return artifact.getId();
    }

    private void insertDeployVersion(
            Long siteId, Long userId, Long turnId, int version,
            DistValidator.ValidationResult validation, Long distArtifactId, Long srcArtifactId, OffsetDateTime now) {
        DeployVersionDO dv = new DeployVersionDO();
        dv.setSiteId(siteId);
        dv.setUserId(userId);
        dv.setTurnId(turnId);
        dv.setVersion(version);
        dv.setContentHash(validation.contentHash());
        dv.setStatus(DeployVersionStatusEnum.PREVIEW.getCode());
        dv.setFileCount(validation.fileCount());
        dv.setSizeBytes(validation.totalBytes());
        dv.setArtifactId(distArtifactId);
        dv.setSrcArtifactId(srcArtifactId);
        dv.setCreatedAt(now);
        requireDeployVersionMapper().insert(dv);
    }

    private void updateSiteAfterBuild(SiteDO siteDO, String title, int nextVersion, OffsetDateTime now) {
        siteDO.setTitle(title);
        siteDO.setPreviewVersion(nextVersion);
        siteDO.setStatus(SiteStatusEnum.READY.getCode());
        siteDO.setLastBuildAt(now);
        siteDO.setUpdatedAt(now);
        requireSiteMapper().updateById(siteDO);
    }

    private int resolveNextVersion(Long siteId) {
        List<DeployVersionDO> latest = requireDeployVersionMapper().selectList(
                new LambdaQueryWrapper<DeployVersionDO>()
                        .select(DeployVersionDO::getVersion)
                        .eq(DeployVersionDO::getSiteId, siteId)
                        .orderByDesc(DeployVersionDO::getVersion)
                        .last("LIMIT 1"));
        if (latest.isEmpty() || latest.get(0).getVersion() == null) {
            return 1;
        }
        return latest.get(0).getVersion() + 1;
    }

    private void scheduleLocalCacheCleanup(Long userId, Long siteId, Integer currentVersion) {
        int maxKeep = properties.getSite().getMaxLocalVersions();
        if (maxKeep <= 0 || asyncExecutor == null) {
            return;
        }
        asyncExecutor.submit(() -> {
            try {
                evictOldLocalVersions(userId, siteId, currentVersion, maxKeep);
            } catch (Exception e) {
                logger.warn("本地热缓存回收失败，siteId={}, error={}", siteId, e.getMessage());
            }
        });
    }

    private void evictOldLocalVersions(Long userId, Long siteId, Integer currentVersion, int maxKeep) throws IOException {
        Path siteDir = urlBuilder.siteDir(userId, siteId);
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
                ArchiveExtractor.deleteRecursively(siteDir.resolve(SiteConsts.VERSION_PREFIX + v));
                ArchiveExtractor.deleteRecursively(
                        siteDir.resolve(SiteConsts.VERSION_PREFIX + v + SiteConsts.SRC_DIR_SUFFIX));
            }
        }
    }

    private int resolveMaxFiles() {
        return properties.getSite().getMaxFiles() > 0 ? properties.getSite().getMaxFiles() : SiteConsts.DEFAULT_MAX_FILES;
    }

    private long resolveMaxBytes() {
        return properties.getSite().getMaxTotalBytes() > 0
                ? properties.getSite().getMaxTotalBytes()
                : SiteConsts.DEFAULT_MAX_TOTAL_BYTES;
    }

    private static String resolveTitle(String inputTitle, String existingTitle) {
        String candidate = (inputTitle != null && !inputTitle.isBlank())
                ? inputTitle.trim()
                : (existingTitle != null && !existingTitle.isBlank() ? existingTitle : SiteConsts.DEFAULT_SITE_TITLE);
        return candidate.length() > SiteConsts.MAX_SITE_TITLE_LENGTH
                ? candidate.substring(0, SiteConsts.MAX_SITE_TITLE_LENGTH)
                : candidate;
    }

    private static String buildArchiveKey(Long userId, Long siteId, int version, String kind, String sha) {
        String shortSha = (sha == null || sha.isEmpty())
                ? "empty"
                : (sha.length() <= SHORT_HASH_LENGTH ? sha : sha.substring(0, SHORT_HASH_LENGTH));
        return SiteConsts.SITES_DIR_NAME + "/" + userId + "/" + siteId + "/"
                + SiteConsts.VERSION_PREFIX + version + "/" + kind + "-" + shortSha + ".tar.gz";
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

    private SiteMapper requireSiteMapper() {
        if (siteMapper == null) {
            throw new IllegalStateException("SiteMapper 不可用");
        }
        return siteMapper;
    }

    private ArtifactMapper requireArtifactMapper() {
        if (artifactMapper == null) {
            throw new IllegalStateException("ArtifactMapper 不可用");
        }
        return artifactMapper;
    }

    private DeployVersionMapper requireDeployVersionMapper() {
        if (deployVersionMapper == null) {
            throw new IllegalStateException("DeployVersionMapper 不可用");
        }
        return deployVersionMapper;
    }
}
