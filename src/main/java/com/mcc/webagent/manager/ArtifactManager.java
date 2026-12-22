package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.mcc.webagent.common.constant.FileConstant;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.FileSceneEnum;
import com.mcc.webagent.common.util.ArtifactFileUtils;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.mapper.ArtifactMapper;
import com.mcc.webagent.model.param.ArtifactQueryParam;
import com.mcc.webagent.model.param.ArtifactUpdateParam;
import com.mcc.webagent.model.param.SaveWorkspaceFileParam;
import com.mcc.webagent.model.po.ArtifactPO;
import com.mcc.webagent.model.vo.WorkspaceFileArtifactVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 统一产物持久化与对象存储聚合 Manager（聚合 {@link ArtifactMapper} 与 {@link ObjectStorageManager}）：
 * <ul>
 *   <li>通过 {@link #buildQueryWrapper(ArtifactQueryParam)} 与 {@link #buildUpdateWrapper(ArtifactUpdateParam)}
 *       统一收敛全部 {@code artifact} 表条件拼装，提供标准原子 CRUD（{@code find*} / {@code list} / {@code insert*} / {@code update} / {@code delete*}）；</li>
 *   <li>将 DB 元数据查询与 MinIO 对象流读写清晰解耦，供 Web 上传、IM 附件、Task 沙箱与老站点归档还原共同复用。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-20
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ArtifactManager {

    private static final int MAX_STAGED_UPLOAD_FILES = 20;
    private static final int MAX_MULTIMODAL_IMAGES_PER_TURN = 8;
    private static final long DEFAULT_MAX_WORKSPACE_FILE_BYTES = 20L * 1024 * 1024;

    private final ArtifactMapper artifactMapper;
    private final ObjectStorageManager storageManager;
    private final WebAgentProperties properties;

    /**
     * 待灌入沙箱工作区或模型多模态输入的已就绪上传文件条目（纯存储层值载体，零 AI 框架依赖）。
     */
    public record StagedUploadFile(
            Long artifactId,
            String safeFilename,
            String containerPath,
            String contentType,
            long sizeBytes,
            byte[] bytes) {
    }

    // ======================== 标准原子 CRUD ========================

    public ArtifactPO findById(Long id) {
        if (id == null || id <= 0L) {
            return null;
        }
        return artifactMapper.selectById(id);
    }

    public ArtifactPO findOne(ArtifactQueryParam query) {
        if (query == null) {
            return null;
        }
        LambdaQueryWrapper<ArtifactPO> wrapper = buildQueryWrapper(query);
        if (query.getLimit() == null) {
            wrapper.last("LIMIT 1");
        }
        List<ArtifactPO> rows = artifactMapper.selectList(wrapper);
        return (rows != null && !rows.isEmpty()) ? rows.get(0) : null;
    }

    public List<ArtifactPO> list(ArtifactQueryParam query) {
        if (query == null) {
            return Collections.emptyList();
        }
        List<ArtifactPO> rows = artifactMapper.selectList(buildQueryWrapper(query));
        return rows != null ? rows : Collections.emptyList();
    }

    public ArtifactPO insert(ArtifactPO po) {
        if (po.getCreatedAt() == null) {
            po.setCreatedAt(OffsetDateTime.now());
        }
        artifactMapper.insert(po);
        return po;
    }

    public int update(ArtifactUpdateParam update) {
        if (update == null) {
            return 0;
        }
        LambdaUpdateWrapper<ArtifactPO> where = buildUpdateWhereWrapper(update);
        if (where.isEmptyOfWhere()) {
            return 0;
        }
        ArtifactPO patch = BeanCopyUtils.copy(update, ArtifactPO::new);
        patch.setId(null);
        if (!BeanCopyUtils.hasNonNullProperty(patch) && !StringUtils.hasText(where.getSqlSet())) {
            return 0;
        }
        return artifactMapper.update(patch, where);
    }

    public int deleteById(Long id) {
        if (id == null || id <= 0L) {
            return 0;
        }
        return artifactMapper.deleteById(id);
    }

    public int delete(ArtifactQueryParam query) {
        if (query == null) {
            return 0;
        }
        return artifactMapper.delete(buildQueryWrapper(query));
    }

    // ======================== 对象存储读写 ========================

    public String resolveBucket(String existingBucket) {
        if (StringUtils.hasText(existingBucket)) {
            return existingBucket;
        }
        return storageManager.defaultBucket();
    }

    public void putObjectBytes(String bucket, String objectKey, byte[] content, String contentType) {
        storageManager.putObject(bucket, objectKey, new ByteArrayInputStream(content), content.length, contentType);
    }

    public InputStream openObjectStream(ArtifactPO artifact) {
        return storageManager.getObject(resolveBucket(artifact.getBucket()), artifact.getObjectKey());
    }

    public byte[] readObjectBytes(ArtifactPO artifact) {
        if (artifact == null || !StringUtils.hasText(artifact.getObjectKey()) || !storageManager.isAvailable()) {
            return null;
        }
        return readObjectBytes(resolveBucket(artifact.getBucket()), artifact.getObjectKey());
    }

    public byte[] readObjectBytes(String bucket, String objectKey) {
        if (!StringUtils.hasText(objectKey) || !storageManager.isAvailable()) {
            return null;
        }
        try (InputStream in = storageManager.getObject(resolveBucket(bucket), objectKey)) {
            return in.readAllBytes();
        } catch (Exception e) {
            log.warn("读取产物对象字节失败：bucket={}, objectKey={}, error={}", bucket, objectKey, e.getMessage());
            return null;
        }
    }

    // ======================== 高内聚领域组合操作 ========================

    /**
     * 查询指定会话下全部就绪的 {@code UPLOAD} 附件元数据（去重、按 ID 升序、最多 20 个），
     * 作为路径提示与沙箱字节灌入的唯一共享查询源。
     */
    public List<ArtifactPO> listUploadArtifacts(Long userId, Long conversationId, List<Long> turnAttachmentIds) {
        if (conversationId == null) {
            return Collections.emptyList();
        }
        List<ArtifactPO> rows = list(ArtifactQueryParam.builder()
                .conversationId(conversationId)
                .kind(ArtifactKindEnum.UPLOAD.getCode())
                .status(ArtifactStatusEnum.READY.getDbCode())
                .orderByIdAsc(Boolean.TRUE)
                .build());

        Map<Long, ArtifactPO> byId = new LinkedHashMap<>();
        for (ArtifactPO row : rows) {
            if (row != null && row.getId() != null) {
                byId.put(row.getId(), row);
            }
        }
        List<Long> missingIds = new ArrayList<>();
        if (turnAttachmentIds != null) {
            for (Long id : turnAttachmentIds) {
                if (id != null && id > 0L && !byId.containsKey(id)) {
                    missingIds.add(id);
                }
            }
        }
        if (!missingIds.isEmpty()) {
            List<ArtifactPO> extras = list(ArtifactQueryParam.builder()
                    .ids(missingIds)
                    .userId(userId)
                    .kind(ArtifactKindEnum.UPLOAD.getCode())
                    .orderByIdAsc(Boolean.TRUE)
                    .build());
            for (ArtifactPO extra : extras) {
                if (extra != null && extra.getId() != null) {
                    byId.put(extra.getId(), extra);
                }
            }
        }
        if (byId.isEmpty()) {
            return Collections.emptyList();
        }
        List<ArtifactPO> result = new ArrayList<>(Math.min(byId.size(), MAX_STAGED_UPLOAD_FILES));
        for (ArtifactPO art : byId.values()) {
            if (result.size() >= MAX_STAGED_UPLOAD_FILES) {
                break;
            }
            result.add(art);
        }
        return result;
    }

    /**
     * 仅列出会话附件在容器中的目标路径（不读取对象字节），供用户提示词告知模型输入文件位置。
     */
    public List<String> listUploadTargetPaths(Long userId, Long conversationId, List<Long> turnAttachmentIds) {
        return listStagedUploadRefs(userId, conversationId, turnAttachmentIds).stream()
                .map(StagedUploadRef::containerPath)
                .toList();
    }

    /**
     * 组装待同步至容器 {@code uploads/} 的轻量附件引用（零字节读入 JVM；若对象存储支持预签名，则直接附带短期只读 HTTPS URL）。
     */
    public List<StagedUploadRef> listStagedUploadRefs(
            Long userId, Long conversationId, List<Long> turnAttachmentIds) {
        List<ArtifactPO> uploads = listUploadArtifacts(userId, conversationId, turnAttachmentIds);
        if (uploads.isEmpty()) {
            return Collections.emptyList();
        }
        long maxFileBytes = resolveMaxWorkspaceFileBytes();
        List<StagedUploadRef> refs = new ArrayList<>(uploads.size());
        Set<String> usedNames = new LinkedHashSet<>();
        for (ArtifactPO art : uploads) {
            if (art.getSizeBytes() != null && art.getSizeBytes() > maxFileBytes) {
                log.warn("跳过超大上传附件灌入沙箱：artifactId={}, sizeBytes={}", art.getId(), art.getSizeBytes());
                continue;
            }
            String safeName = ArtifactFileUtils.deduplicateFilename(
                    ArtifactFileUtils.sanitizeFilename(art.getFilename(), art.getId()), usedNames);
            String bucket = resolveBucket(art.getBucket());
            String objectKey = art.getObjectKey();
            String presignedUrl = null;
            if (storageManager.isAvailable() && StringUtils.hasText(objectKey)) {
                try {
                    presignedUrl = storageManager.presignGetUrl(bucket, objectKey, Duration.ofMinutes(5))
                            .orElse(null);
                } catch (Exception e) {
                    log.warn("签发附件预签名 URL 失败，将自动降级为内存传输：artifactId={}, err={}",
                            art.getId(), e.getMessage());
                }
            }
            refs.add(new StagedUploadRef(
                    art.getId(), safeName, "uploads/" + safeName, bucket, objectKey, presignedUrl));
        }
        return refs;
    }

    /**
     * 沙箱附件轻量同步引用（优先走对象存储预签名 URL 直拉，未配置预签名时按需降级读取字节）。
     */
    public record StagedUploadRef(
            Long artifactId,
            String safeFilename,
            String containerPath,
            String bucket,
            String objectKey,
            String presignedUrl) {
    }

    /**
     * 组装待灌入容器 {@code /workspace/uploads/} 的上传文件列表（复用 {@link #listUploadArtifacts} 与 {@link #readObjectBytes}）。
     */
    public List<StagedUploadFile> listStagedUploadFiles(Long userId, Long conversationId, List<Long> turnAttachmentIds) {
        if (!storageManager.isAvailable()) {
            return Collections.emptyList();
        }
        List<ArtifactPO> uploads = listUploadArtifacts(userId, conversationId, turnAttachmentIds);
        if (uploads.isEmpty()) {
            return Collections.emptyList();
        }
        long maxFileBytes = resolveMaxWorkspaceFileBytes();
        List<StagedUploadFile> staged = new ArrayList<>(uploads.size());
        Set<String> usedNames = new LinkedHashSet<>();
        for (ArtifactPO art : uploads) {
            if (art.getSizeBytes() != null && art.getSizeBytes() > maxFileBytes) {
                log.warn("跳过超大上传附件灌入沙箱：artifactId={}, sizeBytes={}", art.getId(), art.getSizeBytes());
                continue;
            }
            byte[] bytes = readObjectBytes(art);
            if (bytes == null || bytes.length > maxFileBytes) {
                continue;
            }
            String safeName = ArtifactFileUtils.deduplicateFilename(
                    ArtifactFileUtils.sanitizeFilename(art.getFilename(), art.getId()), usedNames);
            String resolvedType = StringUtils.hasText(art.getContentType())
                    ? art.getContentType().trim()
                    : FileSceneEnum.resolveContentTypeByExtension(ArtifactFileUtils.extractExtension(safeName));
            staged.add(new StagedUploadFile(
                    art.getId(),
                    safeName,
                    "uploads/" + safeName,
                    resolvedType,
                    bytes.length,
                    bytes));
        }
        return staged;
    }

    /**
     * 读取本轮 {@code turnAttachmentIds} 中已就绪的安全图片文件字节与 MIME（仅处理当轮图片附件，
     * 文档类附件自动跳过并交由 Task 沙箱解析；单张上限 {@value FileConstant#DEFAULT_MAX_BYTES} 字节，单轮最多 {@value #MAX_MULTIMODAL_IMAGES_PER_TURN} 张）。
     */
    public List<StagedUploadFile> listTurnImageFiles(Long userId, List<Long> turnAttachmentIds) {
        if (userId == null || CollectionUtils.isEmpty(turnAttachmentIds) || !storageManager.isAvailable()) {
            return Collections.emptyList();
        }
        List<Long> validIds = turnAttachmentIds.stream()
                .filter(id -> id != null && id > 0L)
                .distinct()
                .limit(MAX_STAGED_UPLOAD_FILES)
                .toList();
        if (validIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<ArtifactPO> rows = list(ArtifactQueryParam.builder()
                .ids(validIds)
                .userId(userId)
                .kind(ArtifactKindEnum.UPLOAD.getCode())
                .status(ArtifactStatusEnum.READY.getDbCode())
                .orderByIdAsc(Boolean.TRUE)
                .build());
        if (rows.isEmpty()) {
            return Collections.emptyList();
        }
        List<StagedUploadFile> images = new ArrayList<>();
        for (ArtifactPO art : rows) {
            if (images.size() >= MAX_MULTIMODAL_IMAGES_PER_TURN) {
                break;
            }
            String imageMime = resolveSafeImageMimeType(art);
            if (imageMime == null) {
                continue;
            }
            if (art.getSizeBytes() != null && art.getSizeBytes() > FileConstant.DEFAULT_MAX_BYTES) {
                log.warn("跳过超大图片多模态读取：artifactId={}, sizeBytes={}", art.getId(), art.getSizeBytes());
                continue;
            }
            byte[] bytes = readObjectBytes(art);
            if (bytes == null || bytes.length == 0 || bytes.length > FileConstant.DEFAULT_MAX_BYTES) {
                continue;
            }
            String safeName = ArtifactFileUtils.sanitizeFilename(art.getFilename(), art.getId());
            images.add(new StagedUploadFile(
                    art.getId(), safeName, "uploads/" + safeName, imageMime, bytes.length, bytes));
        }
        return images;
    }

    private static String resolveSafeImageMimeType(ArtifactPO art) {
        if (art == null) {
            return null;
        }
        String ext = ArtifactFileUtils.extractExtension(art.getFilename());
        if (FileSceneEnum.isSafeInlineImageExtension(ext)) {
            return FileSceneEnum.resolveContentTypeByExtension(ext);
        }
        String ct = art.getContentType();
        if (StringUtils.hasText(ct)) {
            String lower = ct.trim().toLowerCase(Locale.ROOT);
            int semi = lower.indexOf(';');
            if (semi > 0) {
                lower = lower.substring(0, semi).trim();
            }
            if ("image/png".equals(lower) || "image/jpeg".equals(lower)
                    || "image/webp".equals(lower) || "image/gif".equals(lower)) {
                return lower;
            }
            if ("image/jpg".equals(lower)) {
                return "image/jpeg";
            }
        }
        return null;
    }

    /**
     * 读取指定站点最新版本的 {@code SITE_SRC}（{@code src.tar.gz}）归档字节。
     */
    public byte[] findLatestSiteSourceArchiveBytes(Long siteId) {
        if (siteId == null) {
            return null;
        }
        ArtifactPO srcArt = findOne(ArtifactQueryParam.builder()
                .siteId(siteId)
                .kind(ArtifactKindEnum.SITE_SRC.getCode())
                .status(ArtifactStatusEnum.READY.getDbCode())
                .orderByIdAsc(Boolean.FALSE)
                .limit(1)
                .build());
        return readObjectBytes(srcArt);
    }

    /**
     * 将沙箱内工作区交付文件上传 MinIO 并持久化为 {@code artifact(kind='workspace_file')}。
     */
    public WorkspaceFileArtifactVO insertWorkspaceFile(SaveWorkspaceFileParam param) {
        byte[] content = param.getContent();
        String safeFilename = ArtifactFileUtils.sanitizeFilename(param.getFilename(), null);
        String bucket = resolveBucket(null);
        String objectKey = "workspace-files/"
                + param.getUserId() + "/"
                + param.getConversationId() + "/"
                + param.getTurnId() + "/"
                + UUID.randomUUID().toString().replace("-", "").substring(0, 12) + "-" + safeFilename;
        String contentType = StringUtils.hasText(param.getContentType())
                ? param.getContentType()
                : FileConstant.DEFAULT_CONTENT_TYPE;

        putObjectBytes(bucket, objectKey, content, contentType);

        Map<String, Object> meta = new LinkedHashMap<>(8);
        meta.put("sourcePath", param.getSourcePath());
        meta.put("extension", param.getExtension());
        meta.put("previewMode", param.getPreviewMode());
        if (StringUtils.hasText(param.getDescription())) {
            meta.put("description", param.getDescription().trim());
        }

        ArtifactPO po = new ArtifactPO();
        po.setUserId(param.getUserId());
        po.setConversationId(param.getConversationId());
        po.setTurnId(param.getTurnId());
        po.setKind(ArtifactKindEnum.WORKSPACE_FILE.getCode());
        po.setStatus(ArtifactStatusEnum.READY.getDbCode());
        po.setTitle(StringUtils.hasText(param.getTitle()) ? param.getTitle().trim() : safeFilename);
        po.setBucket(bucket);
        po.setObjectKey(objectKey);
        po.setFilename(safeFilename);
        po.setContentType(contentType);
        po.setSizeBytes((long) content.length);
        po.setSha256(ArtifactFileUtils.sha256Hex(content));
        po.setMeta(meta);
        insert(po);

        return ArtifactFileUtils.toWorkspaceFileVO(po);
    }

    /**
     * 查询指定会话全部已就绪的 {@code WORKSPACE_FILE} 产物列表（按 ID 升序）。
     */
    public List<WorkspaceFileArtifactVO> listWorkspaceFilesByConversationId(Long conversationId) {
        if (conversationId == null) {
            return Collections.emptyList();
        }
        List<ArtifactPO> rows = list(ArtifactQueryParam.builder()
                .conversationId(conversationId)
                .kind(ArtifactKindEnum.WORKSPACE_FILE.getCode())
                .status(ArtifactStatusEnum.READY.getDbCode())
                .orderByIdAsc(Boolean.TRUE)
                .build());
        if (rows.isEmpty()) {
            return Collections.emptyList();
        }
        return rows.stream().map(ArtifactFileUtils::toWorkspaceFileVO).toList();
    }

    // ======================== 统一 Query / Update Wrapper 构建器 ========================

    private LambdaQueryWrapper<ArtifactPO> buildQueryWrapper(ArtifactQueryParam q) {
        return Wrappers.<ArtifactPO>lambdaQuery()
                .eq(q.getId() != null, ArtifactPO::getId, q.getId())
                .in(!CollectionUtils.isEmpty(q.getIds()), ArtifactPO::getId, q.getIds())
                .eq(q.getUserId() != null, ArtifactPO::getUserId, q.getUserId())
                .eq(q.getConversationId() != null, ArtifactPO::getConversationId, q.getConversationId())
                .eq(q.getSiteId() != null, ArtifactPO::getSiteId, q.getSiteId())
                .eq(q.getTurnId() != null, ArtifactPO::getTurnId, q.getTurnId())
                .eq(StringUtils.hasText(q.getKind()), ArtifactPO::getKind, q.getKind())
                .in(!CollectionUtils.isEmpty(q.getKinds()), ArtifactPO::getKind, q.getKinds())
                .eq(StringUtils.hasText(q.getStatus()), ArtifactPO::getStatus, q.getStatus())
                .in(!CollectionUtils.isEmpty(q.getStatuses()), ArtifactPO::getStatus, q.getStatuses())
                .orderBy(q.getOrderByIdAsc() != null, Boolean.TRUE.equals(q.getOrderByIdAsc()), ArtifactPO::getId)
                .last(q.getLimit() != null && q.getLimit() > 0, "LIMIT " + q.getLimit());
    }

    private LambdaUpdateWrapper<ArtifactPO> buildUpdateWhereWrapper(ArtifactUpdateParam u) {
        return Wrappers.<ArtifactPO>lambdaUpdate()
                .eq(u.getId() != null, ArtifactPO::getId, u.getId())
                .in(!CollectionUtils.isEmpty(u.getIds()), ArtifactPO::getId, u.getIds())
                .eq(u.getMatchUserId() != null, ArtifactPO::getUserId, u.getMatchUserId())
                .eq(u.getMatchConversationId() != null, ArtifactPO::getConversationId, u.getMatchConversationId())
                .isNull(u.isMatchConversationIdIsNull(), ArtifactPO::getConversationId)
                .eq(StringUtils.hasText(u.getMatchKind()), ArtifactPO::getKind, u.getMatchKind());
    }

    private long resolveMaxWorkspaceFileBytes() {
        long configured = properties.getSandbox().getMaxWorkspaceFileBytes();
        return configured > 0L ? configured : DEFAULT_MAX_WORKSPACE_FILE_BYTES;
    }
}
