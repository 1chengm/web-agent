package com.mcc.webagent.controller;

import com.mcc.webagent.common.constant.HttpHeaderConstant;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.result.Result;
import com.mcc.webagent.common.util.ArtifactDownloadSignUtils;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.ArtifactDownloadDTO;
import com.mcc.webagent.model.vo.ArtifactUploadVO;
import com.mcc.webagent.service.ArtifactService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;

/**
 * 通用非站点产物（参考文档附件上传、PPT 在线预览、本人鉴权下载与无状态 HMAC 签名公开下载）控制器。
 *
 * @author mcc
 * @since 2026-11-24
 */
@RestController
@RequestMapping("/api/artifacts")
@RequiredArgsConstructor
public class ArtifactController {

    private final ArtifactService artifactService;
    private final WebAgentProperties properties;
    private final JwtUtils jwtUtils;

    /**
     * 上传参考文档附件（支持 {@code conversationId} 为空以兼容新会话草稿态提前上传）。
     */
    @PostMapping("/upload")
    public Result<ArtifactUploadVO> upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "conversationId", required = false) Long conversationId) {
        Long userId = UserContextUtils.requireUserId();
        return Result.ok(artifactService.uploadAttachment(userId, conversationId, file));
    }

    /**
     * 获取产物在线预览内容（PPT 返回 {@code PptDeckVO}）。
     */
    @GetMapping("/{id}/content")
    public Result<Object> getContent(@PathVariable Long id) {
        Long userId = UserContextUtils.requireUserId();
        return Result.ok(artifactService.getArtifactContent(userId, id));
    }

    /**
     * 下载产物二进制流（如原生可编辑 {@code .pptx}），强制附件下载并禁用 MIME 嗅探。
     */
    @GetMapping("/{id}/download")
    public ResponseEntity<Resource> download(@PathVariable Long id) {
        Long userId = UserContextUtils.requireUserId();
        return buildDownloadResponse(artifactService.openDownload(userId, id));
    }

    /**
     * 免登 HMAC-SHA256 签名公开下载已就绪的 {@code .pptx} 产物（供 IM 渠道直链与富媒体拉取）。
     * URL 路径末段显式携带文件名（如 {@code deck-42.pptx}）以辅助移动端/IM 媒体抓取器识别扩展名，
     * 实际响应头 {@code Content-Disposition} 仍严格输出数据库中记录的真实文件名。
     */
    @GetMapping("/{id}/public-download/{filename}")
    public ResponseEntity<Resource> publicSignedDownload(
            @PathVariable Long id,
            @PathVariable String filename,
            @RequestParam(value = "exp", required = false) Long exp,
            @RequestParam(value = "sig", required = false) String sig) {
        if (id == null || id <= 0L || exp == null || sig == null || sig.isBlank()) {
            throw BusinessException.of(ErrorCodeEnum.ARTIFACT_DOWNLOAD_SIGN_INVALID);
        }
        String effectiveSecret = ArtifactDownloadSignUtils.resolveEffectiveSecret(
                properties.getChannel().getDownloadSignSecret(),
                jwtUtils.getEffectiveSecretRaw());
        if (!ArtifactDownloadSignUtils.verify(id, exp, sig, effectiveSecret)) {
            throw BusinessException.of(ErrorCodeEnum.ARTIFACT_DOWNLOAD_SIGN_INVALID);
        }
        return buildDownloadResponse(artifactService.openPublicSignedDownload(id));
    }

    private static ResponseEntity<Resource> buildDownloadResponse(ArtifactDownloadDTO dto) {
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(dto.filename(), StandardCharsets.UTF_8)
                .build();

        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(dto.contentType()))
                .header(HttpHeaderConstant.X_CONTENT_TYPE_OPTIONS, HttpHeaderConstant.X_CONTENT_TYPE_OPTIONS_NOSNIFF)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString());
        if (dto.sizeBytes() != null && dto.sizeBytes() >= 0L) {
            builder.contentLength(dto.sizeBytes());
        }
        return builder.body(new InputStreamResource(dto.stream()));
    }
}
