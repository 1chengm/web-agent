package com.mcc.webagent.file.impl;

import com.mcc.webagent.common.ApiException;
import com.mcc.webagent.common.dto.FileUploadVO;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.file.FileStorageService;
import com.mcc.webagent.site.ObjectStoragePort;
import com.mcc.webagent.site.StorageException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 基于 MinIO（{@link ObjectStoragePort}）的通用文件存储服务实现。
 * 对象键按 {@code {dir}/{yyyyMMdd}/{uuid}.{ext}} 组织，返回的 URL 为完整公网地址。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Service
public class MinioFileStorageServiceImpl implements FileStorageService {

    private static final Logger logger = LoggerFactory.getLogger(MinioFileStorageServiceImpl.class);

    /**
     * 单文件大小上限（字节，10MB）。
     */
    private static final long MAX_FILE_BYTES = 10L * 1024L * 1024L;

    /**
     * 业务目录名白名单正则（禁止路径穿越）。
     */
    private static final Pattern SAFE_DIR_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{1,32}$");

    private static final DateTimeFormatter DATE_DIR_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd");

    /**
     * 允许上传的图片扩展名与 Content-Type 映射。
     */
    private static final Map<String, String> IMAGE_TYPES = Map.of(
            "png", "image/png",
            "jpg", "image/jpeg",
            "jpeg", "image/jpeg",
            "gif", "image/gif",
            "webp", "image/webp");

    private final ObjectProvider<ObjectStoragePort> storagePortProvider;
    private final WebAgentProperties properties;

    public MinioFileStorageServiceImpl(
            ObjectProvider<ObjectStoragePort> storagePortProvider,
            WebAgentProperties properties) {
        this.storagePortProvider = storagePortProvider;
        this.properties = properties;
    }

    @Override
    public FileUploadVO upload(String dir, MultipartFile file) {
        if (dir == null || !SAFE_DIR_PATTERN.matcher(dir).matches()) {
            throw ApiException.of(ErrorCodeEnum.INVALID_PARAM, "非法上传目录");
        }
        if (file == null || file.isEmpty()) {
            throw ApiException.of(ErrorCodeEnum.MISSING_PARAM, "上传文件不能为空");
        }
        if (file.getSize() > MAX_FILE_BYTES) {
            throw ApiException.of(ErrorCodeEnum.INVALID_PARAM, "文件大小不能超过 10MB");
        }

        String extension = resolveImageExtension(file);
        ObjectStoragePort storagePort = requireStorage();
        WebAgentProperties.Minio minio = properties.getMinio();
        String objectKey = dir + "/" + LocalDate.now().format(DATE_DIR_FORMATTER)
                + "/" + UUID.randomUUID().toString().replace("-", "") + "." + extension;

        try {
            storagePort.ensureBucket(minio.getBucket());
            try (InputStream in = file.getInputStream()) {
                storagePort.putObject(minio.getBucket(), objectKey, in, file.getSize(), IMAGE_TYPES.get(extension));
            }
        } catch (StorageException e) {
            logger.error("上传文件到对象存储失败，objectKey={}", objectKey, e);
            throw ApiException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "文件上传失败，请稍后重试");
        } catch (Exception e) {
            logger.error("读取上传文件失败，objectKey={}", objectKey, e);
            throw ApiException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "文件上传失败，请稍后重试");
        }

        FileUploadVO vo = new FileUploadVO();
        vo.setObjectKey(objectKey);
        vo.setUrl(buildPublicUrl(objectKey));
        vo.setContentType(IMAGE_TYPES.get(extension));
        vo.setSize(file.getSize());
        return vo;
    }

    @Override
    public void deleteByUrl(String url) {
        if (url == null || url.isBlank()) {
            return;
        }
        String objectKey = resolveObjectKey(url);
        if (objectKey == null) {
            return;
        }
        ObjectStoragePort storagePort = storagePortProvider.getIfAvailable();
        if (storagePort == null) {
            return;
        }
        try {
            storagePort.deleteObject(properties.getMinio().getBucket(), objectKey);
        } catch (StorageException e) {
            logger.warn("删除对象存储文件失败，objectKey={}, error={}", objectKey, e.getMessage());
        }
    }

    @Override
    public boolean isAvailable() {
        return storagePortProvider.getIfAvailable() != null;
    }

    @Override
    public StoredFile load(String objectKey) {
        if (objectKey == null || objectKey.isBlank() || objectKey.contains("..")) {
            throw ApiException.notFound("File not found");
        }
        ObjectStoragePort storagePort = requireStorage();
        String bucket = properties.getMinio().getBucket();
        if (!storagePort.exists(bucket, objectKey)) {
            throw ApiException.notFound("File not found");
        }
        try (InputStream in = storagePort.getObject(bucket, objectKey);
             ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
            in.transferTo(buffer);
            return new StoredFile(buffer.toByteArray(), contentTypeOf(objectKey));
        } catch (StorageException e) {
            logger.error("读取对象存储文件失败，objectKey={}", objectKey, e);
            throw ApiException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "文件读取失败");
        } catch (Exception e) {
            logger.error("读取对象存储文件流失败，objectKey={}", objectKey, e);
            throw ApiException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "文件读取失败");
        }
    }

    /**
     * 按扩展名推断媒体类型。
     */
    private static String contentTypeOf(String objectKey) {
        int dot = objectKey.lastIndexOf('.');
        if (dot < 0) {
            return "application/octet-stream";
        }
        String ext = objectKey.substring(dot + 1).toLowerCase(Locale.ROOT);
        return IMAGE_TYPES.getOrDefault(ext, "application/octet-stream");
    }

    /**
     * 拼装对象的完整访问 URL：优先使用本服务的公开读接口前缀，其次对象存储公网前缀。
     */
    private String buildPublicUrl(String objectKey) {
        WebAgentProperties.Minio minio = properties.getMinio();
        String serveBase = minio.getServeBaseUrl();
        if (serveBase != null && !serveBase.isBlank()) {
            return stripTrailingSlash(serveBase) + "/api/files/view/" + objectKey;
        }
        String base = minio.getPublicBaseUrl();
        if (base == null || base.isBlank()) {
            base = stripTrailingSlash(minio.getEndpoint()) + "/" + minio.getBucket();
        }
        return stripTrailingSlash(base) + "/" + objectKey;
    }

    /**
     * 从完整 URL 还原对象键，无法识别时返回 {@code null}。
     */
    private String resolveObjectKey(String url) {
        WebAgentProperties.Minio minio = properties.getMinio();
        String serveBase = minio.getServeBaseUrl();
        if (serveBase != null && !serveBase.isBlank()) {
            String servePrefix = stripTrailingSlash(serveBase) + "/api/files/view/";
            if (url.startsWith(servePrefix)) {
                return url.substring(servePrefix.length());
            }
        }
        String base = minio.getPublicBaseUrl();
        if (base == null || base.isBlank()) {
            base = stripTrailingSlash(minio.getEndpoint()) + "/" + minio.getBucket();
        }
        String normalizedBase = stripTrailingSlash(base) + "/";
        if (!url.startsWith(normalizedBase)) {
            return null;
        }
        String key = url.substring(normalizedBase.length());
        return key.isBlank() ? null : key;
    }

    /**
     * 解析图片扩展名，非图片或缺失扩展名时抛出参数异常。
     */
    private static String resolveImageExtension(MultipartFile file) {
        String originalName = file.getOriginalFilename();
        if (originalName != null && originalName.contains(".")) {
            String ext = originalName.substring(originalName.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            if (IMAGE_TYPES.containsKey(ext)) {
                return ext;
            }
        }
        String contentType = file.getContentType();
        if (contentType != null) {
            for (Map.Entry<String, String> entry : IMAGE_TYPES.entrySet()) {
                if (entry.getValue().equalsIgnoreCase(contentType)) {
                    return entry.getKey();
                }
            }
        }
        throw ApiException.of(ErrorCodeEnum.INVALID_PARAM, "仅支持 PNG/JPEG/GIF/WebP 图片");
    }

    private ObjectStoragePort requireStorage() {
        ObjectStoragePort port = storagePortProvider.getIfAvailable();
        if (port == null) {
            throw ApiException.of(ErrorCodeEnum.STORAGE_UNAVAILABLE);
        }
        return port;
    }

    private static String stripTrailingSlash(String value) {
        if (value == null) {
            return "";
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}