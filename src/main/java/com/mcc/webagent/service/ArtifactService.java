package com.mcc.webagent.service;

import com.mcc.webagent.model.dto.ArtifactDownloadDTO;
import com.mcc.webagent.model.vo.ArtifactUploadVO;
import org.springframework.web.multipart.MultipartFile;

/**
 * 通用非站点产物（文档附件上传、PPT 在线预览与二进制下载）服务接口（严禁暴露 {@code model.po.*}）。
 *
 * @author web-agent
 * @since 2026-11-28
 */
public interface ArtifactService {

    /**
     * 上传参考文档附件并写入归属当前用户的 {@code artifact(kind=upload, status=READY)} 记录；
     * 允许 {@code conversationId == null}（新会话草稿态提前上传，提交轮次时再校验回填）。
     */
    ArtifactUploadVO uploadAttachment(Long userId, Long conversationId, MultipartFile file);

    /**
     * 将 IM 入站下载的二进制文件/图片归档至 MinIO 并写入 {@code artifact(kind=upload, status=READY)}。
     */
    ArtifactUploadVO uploadAttachmentBytes(
            Long userId, Long conversationId, String filename, String contentType, byte[] bytes);

    /**
     * 鉴权获取指定产物的内容视图（PPT 产物返回 {@code PptDeckVO}）。
     */
    Object getArtifactContent(Long userId, Long artifactId);

    /**
     * 鉴权打开指定产物的二进制下载流。
     */
    ArtifactDownloadDTO openDownload(Long userId, Long artifactId);

    /**
     * 供已通过无状态 HMAC 验签的公开下载端点使用，放行 {@code status == READY} 的 {@code ppt_file} 与 {@code workspace_file} 产物。
     */
    ArtifactDownloadDTO openPublicSignedDownload(Long artifactId);
}
