package com.mcc.webagent.controller;

import com.mcc.webagent.common.constant.HttpHeaderConstant;
import com.mcc.webagent.common.result.Result;
import com.mcc.webagent.common.util.UserContextUtils;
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
 * 通用非站点产物（参考文档附件上传、PPT 在线预览与二进制下载）控制器。
 *
 * @author mcc
 * @since 2026-11-24
 */
@RestController
@RequestMapping("/api/artifacts")
@RequiredArgsConstructor
public class ArtifactController {

    private final ArtifactService artifactService;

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
        ArtifactDownloadDTO dto = artifactService.openDownload(userId, id);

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
