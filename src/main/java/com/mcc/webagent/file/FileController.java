package com.mcc.webagent.file;

import com.mcc.webagent.auth.AuthenticatedUser;
import com.mcc.webagent.common.ApiException;
import com.mcc.webagent.common.dto.FileUploadVO;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.time.Duration;

/**
 * 通用文件上传 REST 控制器：业务侧（头像、附件等）统一通过本接口上传文件到 MinIO，
 * 拿到完整 URL 后再提交各自的资料更新请求。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@RestController
@RequestMapping("/api/files")
public class FileController {

    private final FileStorageService fileStorageService;

    public FileController(FileStorageService fileStorageService) {
        this.fileStorageService = fileStorageService;
    }

    /**
     * 上传单个文件并返回完整访问 URL。
     *
     * @param user 当前登录用户
     * @param dir  业务目录前缀（默认 {@code uploads}）
     * @param file 上传文件
     * @return 上传结果视图对象
     */
    @PostMapping("/upload")
    public ResponseEntity<FileUploadVO> upload(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam(value = "dir", defaultValue = "uploads") String dir,
            @RequestParam("file") MultipartFile file) {
        if (user == null) {
            throw ApiException.unauthorized("Unauthorized");
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(fileStorageService.upload(dir, file));
    }

    /**
     * 公开读取已上传文件（对象键含随机 UUID，不可枚举；用于头像等展示场景）。
     *
     * @param objectKey 对象键（含目录前缀）
     * @return 文件字节流
     */
    @GetMapping("/view/{*objectKey}")
    public ResponseEntity<byte[]> view(@PathVariable String objectKey) {
        String key = objectKey.startsWith("/") ? objectKey.substring(1) : objectKey;
        FileStorageService.StoredFile stored = fileStorageService.load(key);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(stored.contentType()))
                .cacheControl(CacheControl.maxAge(Duration.ofDays(7)).cachePublic())
                .body(stored.content());
    }
}