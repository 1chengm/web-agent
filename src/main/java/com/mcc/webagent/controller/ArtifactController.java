package com.mcc.webagent.controller;

import com.mcc.webagent.common.constant.HttpHeaderConstant;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.FileSceneEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.result.Result;
import com.mcc.webagent.common.util.ArtifactDownloadSignUtils;
import com.mcc.webagent.common.util.ArtifactFileUtils;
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
     * 获取产物在线预览内容（PPT 返回 {@code PptDeckVO}，保留原 JSON 契约不变）。
     */
    @GetMapping("/{id}/content")
    public Result<Object> getContent(@PathVariable Long id) {
        Long userId = UserContextUtils.requireUserId();
        return Result.ok(artifactService.getArtifactContent(userId, id));
    }

    /**
     * 鉴权流式读取产物原始字节（专供 {@code FileArtifactCanvas} 轻预览使用，避免与 {@code /content} PPT JSON 冲突）：
     * 仅对安全栅格图与 PDF 允许 {@code inline}，HTML/SVG 及其他格式强制 {@code attachment} 并附严格防 XSS 响应头。
     */
    @GetMapping("/{id}/raw")
    public ResponseEntity<Resource> raw(@PathVariable Long id) {
        Long userId = UserContextUtils.requireUserId();
        return buildRawPreviewResponse(artifactService.openDownload(userId, id));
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
     * 免登 HMAC-SHA256 签名公开下载已就绪的 {@code .pptx} 产物（零查询参数纯路径模式，供 QQ/飞书直链与富媒体拉取）。
     * 将 {@code exp} 与 {@code sig} 前置到路径段中，确保 URL 严格以 {@code .pptx} 结尾，避免 IM 客户端将查询串拼入文件名。
     */
    @GetMapping("/{id}/public-download/{exp}/{sig}/{filename}")
    public ResponseEntity<Resource> publicPathSignedDownload(
            @PathVariable Long id,
            @PathVariable Long exp,
            @PathVariable String sig,
            @PathVariable String filename) {
        return verifyAndServePublicDownload(id, exp, sig);
    }

    private ResponseEntity<Resource> verifyAndServePublicDownload(Long id, Long exp, String sig) {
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

    private static ResponseEntity<Resource> buildRawPreviewResponse(ArtifactDownloadDTO dto) {
        String ext = ArtifactFileUtils.extractExtension(dto.filename());
        boolean safeInline = FileSceneEnum.isSafeInlineImageExtension(ext) || "pdf".equalsIgnoreCase(ext);
        ContentDisposition disposition = (safeInline ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(dto.filename(), StandardCharsets.UTF_8)
                .build();

        MediaType mediaType;
        try {
            mediaType = MediaType.parseMediaType(dto.contentType());
        } catch (Exception e) {
            mediaType = MediaType.APPLICATION_OCTET_STREAM;
        }
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .contentType(mediaType)
                .header(HttpHeaderConstant.X_CONTENT_TYPE_OPTIONS, HttpHeaderConstant.X_CONTENT_TYPE_OPTIONS_NOSNIFF)
                .header("Content-Security-Policy", "default-src 'none'; sandbox")
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString());
        if (dto.sizeBytes() != null && dto.sizeBytes() >= 0L) {
            builder.contentLength(dto.sizeBytes());
        }
        return builder.body(new InputStreamResource(dto.stream()));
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
