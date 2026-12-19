package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.constant.FileConstant;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.FileSceneEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.ArtifactFileUtils;
import com.mcc.webagent.manager.ArtifactManager;
import com.mcc.webagent.mapper.ChatConversationMapper;
import com.mcc.webagent.model.dto.ArtifactDownloadDTO;
import com.mcc.webagent.model.po.ArtifactPO;
import com.mcc.webagent.model.po.ChatConversationPO;
import com.mcc.webagent.model.vo.ArtifactUploadVO;
import com.mcc.webagent.model.vo.FileUploadVO;
import com.mcc.webagent.service.ArtifactService;
import com.mcc.webagent.service.FileStorageService;
import com.mcc.webagent.service.PptService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * {@link ArtifactService} 默认实现：支持草稿态/会话态参考文档附件上传、本人鉴权预览与流式下载。
 * 全部产物表与 MinIO 存储操作收敛至 {@link ArtifactManager}。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Service
@RequiredArgsConstructor
public class ArtifactServiceImpl implements ArtifactService {

    private final ArtifactManager artifactManager;
    private final ChatConversationMapper conversationMapper;
    private final FileStorageService fileStorageService;
    private final PptService pptService;

    @Override
    public ArtifactUploadVO uploadAttachment(Long userId, Long conversationId, MultipartFile file) {
        validateConversationOwnership(userId, conversationId);

        FileUploadVO uploaded = fileStorageService.upload(FileSceneEnum.ATTACHMENT.name(), file);
        Map<String, Object> meta = new LinkedHashMap<>(4);
        meta.put("url", uploaded.getUrl());

        ArtifactPO artifact = insertUploadArtifact(
                userId, conversationId, uploaded.getObjectKey(),
                uploaded.getOriginalFilename(), uploaded.getContentType(), uploaded.getSize(), meta);
        return new ArtifactUploadVO(
                artifact.getId(),
                uploaded.getOriginalFilename(),
                uploaded.getContentType(),
                uploaded.getSize(),
                uploaded.getUrl());
    }

    @Override
    public ArtifactUploadVO uploadAttachmentBytes(
            Long userId, Long conversationId, String filename, String contentType, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw BusinessException.badRequest("附件内容不能为空");
        }
        if (bytes.length > FileSceneEnum.ATTACHMENT.getMaxSizeBytes()) {
            throw BusinessException.of(ErrorCodeEnum.FILE_SIZE_EXCEEDED, "附件超过 20MB 大小限制");
        }
        String safeFilename = ArtifactFileUtils.sanitizeFilename(filename, null);
        String ext = ArtifactFileUtils.extractExtension(safeFilename);
        if (ext.isEmpty() || !FileSceneEnum.ATTACHMENT.getAllowedMimeMap().containsKey(ext)) {
            throw BusinessException.of(ErrorCodeEnum.FILE_TYPE_NOT_SUPPORTED, "不支持的附件文件类型：" + safeFilename);
        }
        validateConversationOwnership(userId, conversationId);

        String resolvedContentType = StringUtils.hasText(contentType)
                ? contentType.trim()
                : FileSceneEnum.resolveContentTypeByExtension(ext);
        String bucket = artifactManager.resolveBucket(null);
        String objectKey = "attachments/" + userId + "/"
                + UUID.randomUUID().toString().replace("-", "").substring(0, 12) + "-" + safeFilename;
        artifactManager.putObjectBytes(bucket, objectKey, bytes, resolvedContentType);

        ArtifactPO artifact = insertUploadArtifact(
                userId, conversationId, objectKey,
                safeFilename, resolvedContentType, (long) bytes.length, Map.of("source", "im"));
        return new ArtifactUploadVO(
                artifact.getId(),
                safeFilename,
                resolvedContentType,
                (long) bytes.length,
                "/api/artifacts/" + artifact.getId() + "/download");
    }

    @Override
    public Object getArtifactContent(Long userId, Long artifactId) {
        ArtifactPO artifact = findOwnedArtifact(userId, artifactId);
        if (ArtifactKindEnum.PPT_FILE.getCode().equals(artifact.getKind())
                || ArtifactKindEnum.PPT.getCode().equals(artifact.getKind())) {
            return pptService.getDeckByArtifactId(userId, artifactId);
        }
        Map<String, Object> info = new LinkedHashMap<>(8);
        info.put("artifactId", artifact.getId());
        info.put("kind", artifact.getKind());
        info.put("status", artifact.getStatus());
        info.put("title", artifact.getTitle());
        info.put("filename", artifact.getFilename());
        info.put("contentType", artifact.getContentType());
        info.put("sizeBytes", artifact.getSizeBytes());
        info.put("meta", artifact.getMeta());
        return info;
    }

    @Override
    public ArtifactDownloadDTO openDownload(Long userId, Long artifactId) {
        ArtifactPO artifact = findOwnedArtifact(userId, artifactId);
        return openReadyBinaryStream(artifact, artifactId);
    }

    @Override
    public ArtifactDownloadDTO openPublicSignedDownload(Long artifactId) {
        if (artifactId == null || artifactId <= 0L) {
            throw BusinessException.badRequest("产物 ID 非法");
        }
        ArtifactPO artifact = artifactManager.findById(artifactId);
        if (artifact == null) {
            throw BusinessException.notFound("产物不存在：" + artifactId);
        }
        if (!ArtifactKindEnum.PPT_FILE.getCode().equals(artifact.getKind())
                && !ArtifactKindEnum.WORKSPACE_FILE.getCode().equals(artifact.getKind())) {
            throw BusinessException.forbidden("该类型产物不支持公开签名下载");
        }
        return openReadyBinaryStream(artifact, artifactId);
    }

    private void validateConversationOwnership(Long userId, Long conversationId) {
        if (conversationId == null) {
            return;
        }
        ChatConversationPO conv = conversationMapper.selectById(conversationId);
        if (conv == null || Boolean.TRUE.equals(conv.getDeleted())) {
            throw BusinessException.notFound("会话不存在：" + conversationId);
        }
        if (!Objects.equals(userId, conv.getUserId())) {
            throw BusinessException.forbidden("无权向他人会话上传附件：" + conversationId);
        }
    }

    private ArtifactPO insertUploadArtifact(
            Long userId,
            Long conversationId,
            String objectKey,
            String filename,
            String contentType,
            Long sizeBytes,
            Map<String, Object> meta) {
        ArtifactPO artifact = new ArtifactPO();
        artifact.setUserId(userId);
        artifact.setConversationId(conversationId);
        artifact.setKind(ArtifactKindEnum.UPLOAD.getCode());
        artifact.setStatus(ArtifactStatusEnum.READY.getDbCode());
        artifact.setTitle(filename);
        artifact.setBucket(artifactManager.resolveBucket(null));
        artifact.setObjectKey(objectKey);
        artifact.setFilename(filename);
        artifact.setContentType(contentType);
        artifact.setSizeBytes(sizeBytes);
        artifact.setMeta(meta);
        return artifactManager.insert(artifact);
    }

    private ArtifactDownloadDTO openReadyBinaryStream(ArtifactPO artifact, Long artifactId) {
        if (!ArtifactStatusEnum.READY.getDbCode().equals(artifact.getStatus())
                || !StringUtils.hasText(artifact.getObjectKey())) {
            throw BusinessException.badRequest("产物尚未就绪，暂不可下载：" + artifactId);
        }
        InputStream stream = artifactManager.openObjectStream(artifact);
        String filename = StringUtils.hasText(artifact.getFilename())
                ? artifact.getFilename()
                : "artifact-" + artifact.getId();
        String contentType = StringUtils.hasText(artifact.getContentType())
                ? artifact.getContentType()
                : FileConstant.DEFAULT_CONTENT_TYPE;
        return new ArtifactDownloadDTO(artifact.getId(), filename, contentType, artifact.getSizeBytes(), stream);
    }

    private ArtifactPO findOwnedArtifact(Long userId, Long artifactId) {
        if (artifactId == null || artifactId <= 0L) {
            throw BusinessException.badRequest("产物 ID 非法");
        }
        ArtifactPO artifact = artifactManager.findById(artifactId);
        if (artifact == null) {
            throw BusinessException.notFound("产物不存在：" + artifactId);
        }
        if (!Objects.equals(userId, artifact.getUserId())) {
            throw BusinessException.forbidden("无权访问产物：" + artifactId);
        }
        return artifact;
    }
}
