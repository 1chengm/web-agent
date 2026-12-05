package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.constant.FileConstant;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.FileSceneEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.mapper.ArtifactMapper;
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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * {@link ArtifactService} 默认实现：支持草稿态/会话态参考文档附件上传、本人鉴权预览与流式下载。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Service
@RequiredArgsConstructor
public class ArtifactServiceImpl implements ArtifactService {

    private final ArtifactMapper artifactMapper;
    private final ChatConversationMapper conversationMapper;
    private final FileStorageService fileStorageService;
    private final PptService pptService;
    private final ObjectProvider<ObjectStorageManager> storageManagerProvider;
    private final WebAgentProperties properties;

    @Override
    public ArtifactUploadVO uploadAttachment(Long userId, Long conversationId, MultipartFile file) {
        if (conversationId != null) {
            ChatConversationPO conv = conversationMapper.selectById(conversationId);
            if (conv == null || Boolean.TRUE.equals(conv.getDeleted())) {
                throw BusinessException.notFound("会话不存在：" + conversationId);
            }
            if (!Objects.equals(userId, conv.getUserId())) {
                throw BusinessException.forbidden("无权向他人会话上传附件：" + conversationId);
            }
        }

        FileUploadVO uploaded = fileStorageService.upload(FileSceneEnum.ATTACHMENT.name(), file);
        String bucket = properties.getMinio().getBucket();
        Map<String, Object> meta = new LinkedHashMap<>(4);
        meta.put("url", uploaded.getUrl());

        ArtifactPO artifact = new ArtifactPO();
        artifact.setUserId(userId);
        artifact.setConversationId(conversationId);
        artifact.setKind(ArtifactKindEnum.UPLOAD.getCode());
        artifact.setStatus(ArtifactStatusEnum.READY.getDbCode());
        artifact.setTitle(uploaded.getOriginalFilename());
        artifact.setBucket(bucket);
        artifact.setObjectKey(uploaded.getObjectKey());
        artifact.setFilename(uploaded.getOriginalFilename());
        artifact.setContentType(uploaded.getContentType());
        artifact.setSizeBytes(uploaded.getSize());
        artifact.setMeta(meta);
        artifact.setCreatedAt(OffsetDateTime.now());
        artifactMapper.insert(artifact);

        return new ArtifactUploadVO(
                artifact.getId(),
                uploaded.getOriginalFilename(),
                uploaded.getContentType(),
                uploaded.getSize(),
                uploaded.getUrl());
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
        ArtifactPO artifact = artifactMapper.selectById(artifactId);
        if (artifact == null) {
            throw BusinessException.notFound("产物不存在：" + artifactId);
        }
        if (!ArtifactKindEnum.PPT_FILE.getCode().equals(artifact.getKind())) {
            throw BusinessException.forbidden("该类型产物不支持公开签名下载");
        }
        return openReadyBinaryStream(artifact, artifactId);
    }

    private ArtifactDownloadDTO openReadyBinaryStream(ArtifactPO artifact, Long artifactId) {
        if (!ArtifactStatusEnum.READY.getDbCode().equals(artifact.getStatus())
                || artifact.getObjectKey() == null
                || artifact.getObjectKey().isBlank()) {
            throw BusinessException.badRequest("产物尚未就绪，暂不可下载：" + artifactId);
        }
        ObjectStorageManager storageManager = storageManagerProvider.getIfAvailable();
        if (storageManager == null) {
            throw BusinessException.of(ErrorCodeEnum.STORAGE_UNAVAILABLE);
        }
        String bucket = (artifact.getBucket() != null && !artifact.getBucket().isBlank())
                ? artifact.getBucket()
                : properties.getMinio().getBucket();
        InputStream stream = storageManager.getObject(bucket, artifact.getObjectKey());
        String filename = (artifact.getFilename() != null && !artifact.getFilename().isBlank())
                ? artifact.getFilename()
                : "artifact-" + artifact.getId();
        String contentType = (artifact.getContentType() != null && !artifact.getContentType().isBlank())
                ? artifact.getContentType()
                : FileConstant.DEFAULT_CONTENT_TYPE;
        return new ArtifactDownloadDTO(artifact.getId(), filename, contentType, artifact.getSizeBytes(), stream);
    }

    private ArtifactPO findOwnedArtifact(Long userId, Long artifactId) {
        if (artifactId == null || artifactId <= 0L) {
            throw BusinessException.badRequest("产物 ID 非法");
        }
        ArtifactPO artifact = artifactMapper.selectById(artifactId);
        if (artifact == null) {
            throw BusinessException.notFound("产物不存在：" + artifactId);
        }
        if (!Objects.equals(userId, artifact.getUserId())) {
            throw BusinessException.forbidden("无权访问产物：" + artifactId);
        }
        return artifact;
    }
}
