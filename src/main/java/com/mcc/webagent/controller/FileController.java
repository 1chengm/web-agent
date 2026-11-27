package com.mcc.webagent.controller;

import com.mcc.webagent.common.constant.FileConstant;
import com.mcc.webagent.common.constant.HttpHeaderConstant;
import com.mcc.webagent.common.result.Result;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.model.vo.FileUploadVO;
import com.mcc.webagent.service.FileStorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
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
import java.util.List;

/**
 * 通用文件上传与流式读取 REST 控制器（与具体业务表完全解耦）。
 * 支持按 {@code scene}（如 {@code AVATAR}、{@code CHAT_IMAGE}、{@code ATTACHMENT}）或 {@code dir}
 * 执行单文件上传、批量上传与防 XSS 安全流式访问。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@RestController
@RequestMapping("/api/files")
@RequiredArgsConstructor
public class FileController {

    private final FileStorageService fileStorageService;

    /**
     * 单文件上传：{@code scene} 优先于 {@code dir}，缺省回退至 {@code uploads}。
     */
    @PostMapping("/upload")
    public Result<FileUploadVO> upload(
            @RequestParam(value = "dir", defaultValue = FileConstant.DEFAULT_UPLOAD_DIR) String dir,
            @RequestParam(value = "scene", required = false) String scene,
            @RequestParam("file") MultipartFile file) {
        UserContextUtils.requireUserId();
        String target = (scene != null && !scene.isBlank()) ? scene : dir;
        return Result.ok(fileStorageService.upload(target, file));
    }

    /**
     * 批量文件上传：最多支持 {@link FileConstant#MAX_BATCH_UPLOAD_COUNT} 个文件。
     */
    @PostMapping("/upload/batch")
    public Result<List<FileUploadVO>> uploadBatch(
            @RequestParam(value = "dir", defaultValue = FileConstant.DEFAULT_UPLOAD_DIR) String dir,
            @RequestParam(value = "scene", required = false) String scene,
            @RequestParam("files") List<MultipartFile> files) {
        UserContextUtils.requireUserId();
        String target = (scene != null && !scene.isBlank()) ? scene : dir;
        return Result.ok(fileStorageService.uploadBatch(target, files));
    }

    /**
     * 流式公开读取已上传文件：安全图片允许内联预览，非图片强制附件下载并禁用浏览器 MIME 嗅探。
     */
    @GetMapping("/view/{*objectKey}")
    public ResponseEntity<Resource> view(@PathVariable String objectKey) {
        String key = objectKey.startsWith("/") ? objectKey.substring(1) : objectKey;
        FileStorageService.StoredFile stored = fileStorageService.load(key);

        ContentDisposition disposition = stored.inlinePreview()
                ? ContentDisposition.inline().filename(stored.filename(), StandardCharsets.UTF_8).build()
                : ContentDisposition.attachment().filename(stored.filename(), StandardCharsets.UTF_8).build();

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(stored.contentType()))
                .header(HttpHeaderConstant.X_CONTENT_TYPE_OPTIONS, HttpHeaderConstant.X_CONTENT_TYPE_OPTIONS_NOSNIFF)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .cacheControl(CacheControl.maxAge(FileConstant.VIEW_CACHE_DURATION).cachePublic())
                .body(new InputStreamResource(stored.stream()));
    }
}
