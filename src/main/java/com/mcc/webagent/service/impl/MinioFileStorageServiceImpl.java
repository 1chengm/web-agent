package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.constant.FileConstant;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.FileSceneEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.model.param.UploadBytesParam;
import com.mcc.webagent.model.vo.FileUploadVO;
import com.mcc.webagent.service.FileStorageService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 基于 MinIO（{@link ObjectStorageManager}）的通用文件存储服务实现。
 * 与业务表完全解耦，按 {@link FileSceneEnum} 执行类型、体积与安全预览策略，
 * 对象键统一按 {@code {dir}/{yyyyMMdd}/{uuid}.{ext}} 组织。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Service
@RequiredArgsConstructor
public class MinioFileStorageServiceImpl implements FileStorageService {

    private static final Logger logger = LoggerFactory.getLogger(MinioFileStorageServiceImpl.class);

    private final ObjectProvider<ObjectStorageManager> storageManagerProvider;
    private final WebAgentProperties properties;

    /**
     * 解析后的上传目标目录与场景策略组合。
     */
    private record UploadTarget(String dir, FileSceneEnum scene) {
    }

    /**
     * 通过前置校验的待上传文件描述。
     */
    private record ValidatedFile(
            MultipartFile file,
            String extension,
            String contentType,
            String originalFilename) {
    }

    @Override
    public FileUploadVO upload(String dirOrScene, MultipartFile file) {
        UploadTarget target = resolveUploadTarget(dirOrScene);
        ValidatedFile validated = validateSingleFile(target.scene(), file);

        ObjectStorageManager storageManager = requireStorage();
        String bucket = properties.getMinio().getBucket();
        storageManager.ensureBucket(bucket);
        return persistValidatedFile(storageManager, bucket, target.dir(), validated);
    }

    @Override
    public List<FileUploadVO> uploadBatch(String dirOrScene, List<MultipartFile> files) {
        UploadTarget target = resolveUploadTarget(dirOrScene);
        if (files == null || files.isEmpty()) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM, "上传文件列表不能为空");
        }
        if (files.size() > FileConstant.MAX_BATCH_UPLOAD_COUNT) {
            throw BusinessException.of(
                    ErrorCodeEnum.FILE_BATCH_LIMIT_EXCEEDED,
                    "单次批量上传最多支持 " + FileConstant.MAX_BATCH_UPLOAD_COUNT + " 个文件");
        }

        // 先对整批文件做前置校验，避免部分非法文件导致脏对象残留
        List<ValidatedFile> validatedFiles = new ArrayList<>(files.size());
        for (MultipartFile file : files) {
            validatedFiles.add(validateSingleFile(target.scene(), file));
        }

        ObjectStorageManager storageManager = requireStorage();
        String bucket = properties.getMinio().getBucket();
        storageManager.ensureBucket(bucket);

        List<FileUploadVO> results = new ArrayList<>(validatedFiles.size());
        for (ValidatedFile validated : validatedFiles) {
            results.add(persistValidatedFile(storageManager, bucket, target.dir(), validated));
        }
        return results;
    }

    @Override
    public FileUploadVO uploadBytes(UploadBytesParam param) {
        if (param == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM, "上传文件不能为空");
        }
        UploadTarget target = resolveUploadTarget(param.getDirOrScene());
        byte[] data = param.getData();
        if (data == null || data.length == 0) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM, "上传文件不能为空");
        }
        if (data.length > target.scene().getMaxSizeBytes()) {
            long maxMb = Math.max(1L, target.scene().getMaxSizeBytes() / (1024L * 1024L));
            throw BusinessException.of(
                    ErrorCodeEnum.FILE_SIZE_EXCEEDED, "文件大小不能超过 " + maxMb + "MB");
        }
        String resolvedExt = resolveAllowedExtensionFromMeta(target.scene(), param.getExtension(), param.getContentType());
        String resolvedContentType = target.scene().getAllowedMimeMap().get(resolvedExt);
        String safeFilename = sanitizeOriginalFilename(param.getOriginalFilename(), resolvedExt);

        ObjectStorageManager storageManager = requireStorage();
        String bucket = properties.getMinio().getBucket();
        storageManager.ensureBucket(bucket);

        String objectKey = target.dir() + "/" + LocalDate.now().format(FileConstant.DATE_DIR_FORMATTER)
                + "/" + UUID.randomUUID().toString().replace("-", "") + "." + resolvedExt;
        try (InputStream in = new ByteArrayInputStream(data)) {
            storageManager.putObject(bucket, objectKey, in, data.length, resolvedContentType);
        } catch (BusinessException e) {
            logger.error("上传字节文件到对象存储失败，objectKey={}", objectKey, e);
            throw e;
        } catch (Exception e) {
            logger.error("上传字节文件失败，objectKey={}", objectKey, e);
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "文件上传失败，请稍后重试", e);
        }

        FileUploadVO vo = new FileUploadVO();
        vo.setObjectKey(objectKey);
        vo.setUrl(buildPublicUrl(objectKey));
        vo.setContentType(resolvedContentType);
        vo.setSize((long) data.length);
        vo.setOriginalFilename(safeFilename);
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
        ObjectStorageManager storageManager = storageManagerProvider.getIfAvailable();
        if (storageManager == null) {
            return;
        }
        try {
            storageManager.deleteObject(properties.getMinio().getBucket(), objectKey);
        } catch (BusinessException e) {
            logger.warn("删除对象存储文件失败，objectKey={}, error={}", objectKey, e.getMessage());
        }
    }

    @Override
    public boolean isAvailable() {
        return storageManagerProvider.getIfAvailable() != null;
    }

    @Override
    public StoredFile load(String objectKey) {
        if (objectKey == null || objectKey.isBlank()
                || objectKey.contains("..")
                || objectKey.contains("\\")
                || objectKey.indexOf('\0') >= 0) {
            throw BusinessException.of(ErrorCodeEnum.FILE_NOT_FOUND);
        }
        ObjectStorageManager storageManager = requireStorage();
        String bucket = properties.getMinio().getBucket();
        if (!storageManager.exists(bucket, objectKey)) {
            throw BusinessException.of(ErrorCodeEnum.FILE_NOT_FOUND);
        }

        InputStream stream = storageManager.getObject(bucket, objectKey);
        String filename = extractFilenameFromKey(objectKey);
        String ext = extractExtension(filename);
        String contentType = FileSceneEnum.resolveContentTypeByExtension(ext);
        boolean inlinePreview = isInlinePreviewAllowed(objectKey, ext);
        return new StoredFile(stream, contentType, inlinePreview, filename);
    }

    private FileUploadVO persistValidatedFile(
            ObjectStorageManager storageManager,
            String bucket,
            String dir,
            ValidatedFile validated) {

        String objectKey = dir + "/" + LocalDate.now().format(FileConstant.DATE_DIR_FORMATTER)
                + "/" + UUID.randomUUID().toString().replace("-", "") + "." + validated.extension();
        try (InputStream in = validated.file().getInputStream()) {
            storageManager.putObject(bucket, objectKey, in, validated.file().getSize(), validated.contentType());
        } catch (BusinessException e) {
            logger.error("上传文件到对象存储失败，objectKey={}", objectKey, e);
            throw e;
        } catch (Exception e) {
            logger.error("读取上传文件失败，objectKey={}", objectKey, e);
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "文件上传失败，请稍后重试", e);
        }

        FileUploadVO vo = new FileUploadVO();
        vo.setObjectKey(objectKey);
        vo.setUrl(buildPublicUrl(objectKey));
        vo.setContentType(validated.contentType());
        vo.setSize(validated.file().getSize());
        vo.setOriginalFilename(validated.originalFilename());
        return vo;
    }

    private static UploadTarget resolveUploadTarget(String dirOrScene) {
        if (dirOrScene == null || dirOrScene.isBlank()) {
            return new UploadTarget(FileSceneEnum.GENERAL.getDefaultDir(), FileSceneEnum.GENERAL);
        }
        String trimmed = dirOrScene.trim();
        for (FileSceneEnum scene : FileSceneEnum.values()) {
            if (scene.name().equalsIgnoreCase(trimmed) || scene.getDefaultDir().equalsIgnoreCase(trimmed)) {
                return new UploadTarget(scene.getDefaultDir(), scene);
            }
        }
        if (!FileConstant.SAFE_DIR_PATTERN.matcher(trimmed).matches()) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "非法上传目录");
        }
        return new UploadTarget(trimmed, FileSceneEnum.GENERAL);
    }

    private static ValidatedFile validateSingleFile(FileSceneEnum scene, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM, "上传文件不能为空");
        }
        if (file.getSize() > scene.getMaxSizeBytes()) {
            long maxMb = Math.max(1L, scene.getMaxSizeBytes() / (1024L * 1024L));
            throw BusinessException.of(
                    ErrorCodeEnum.FILE_SIZE_EXCEEDED, "文件大小不能超过 " + maxMb + "MB");
        }
        String extension = resolveAllowedExtension(scene, file);
        String contentType = scene.getAllowedMimeMap().get(extension);
        String originalFilename = sanitizeOriginalFilename(file.getOriginalFilename(), extension);
        return new ValidatedFile(file, extension, contentType, originalFilename);
    }

    private static String resolveAllowedExtension(FileSceneEnum scene, MultipartFile file) {
        Map<String, String> allowedTypes = scene.getAllowedMimeMap();
        String originalName = file.getOriginalFilename();
        if (originalName != null && originalName.contains(".")) {
            String ext = extractExtension(originalName);
            if (allowedTypes.containsKey(ext)) {
                return ext;
            }
            throw BusinessException.of(
                    ErrorCodeEnum.FILE_TYPE_NOT_SUPPORTED, "当前场景不支持该文件类型：" + ext);
        }
        String contentType = file.getContentType();
        if (contentType != null) {
            for (Map.Entry<String, String> entry : allowedTypes.entrySet()) {
                if (entry.getValue().equalsIgnoreCase(contentType)) {
                    return entry.getKey();
                }
            }
        }
        throw BusinessException.of(ErrorCodeEnum.FILE_TYPE_NOT_SUPPORTED, "不支持的文件类型");
    }

    private static String resolveAllowedExtensionFromMeta(
            FileSceneEnum scene,
            String rawExtension,
            String rawContentType) {
        Map<String, String> allowedTypes = scene.getAllowedMimeMap();
        if (rawExtension != null && !rawExtension.isBlank()) {
            String ext = rawExtension.trim().toLowerCase(Locale.ROOT);
            if (ext.startsWith(".")) {
                ext = ext.substring(1);
            }
            if (allowedTypes.containsKey(ext)) {
                return ext;
            }
        }
        if (rawContentType != null && !rawContentType.isBlank()) {
            String normalizedMime = rawContentType.split(";")[0].trim().toLowerCase(Locale.ROOT);
            for (Map.Entry<String, String> entry : allowedTypes.entrySet()) {
                if (entry.getValue().equalsIgnoreCase(normalizedMime)) {
                    return entry.getKey();
                }
            }
        }
        throw BusinessException.of(ErrorCodeEnum.FILE_TYPE_NOT_SUPPORTED, "不支持的文件类型");
    }

    private static boolean isInlinePreviewAllowed(String objectKey, String ext) {
        if (!FileSceneEnum.isSafeInlineImageExtension(ext)) {
            return false;
        }
        int slashIdx = objectKey.indexOf('/');
        if (slashIdx > 0) {
            String firstDir = objectKey.substring(0, slashIdx);
            if (FileSceneEnum.ATTACHMENT.getDefaultDir().equalsIgnoreCase(firstDir)) {
                return false;
            }
        }
        return true;
    }

    private static String sanitizeOriginalFilename(String rawFilename, String fallbackExt) {
        if (rawFilename == null || rawFilename.isBlank()) {
            return "file." + fallbackExt;
        }
        String normalized = rawFilename.replace('\\', '/');
        int lastSlash = normalized.lastIndexOf('/');
        String base = lastSlash >= 0 ? normalized.substring(lastSlash + 1) : normalized;
        StringBuilder cleaned = new StringBuilder(base.length());
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (c >= 0x20 && c != 0x7F && c != '"' && c != ';') {
                cleaned.append(c);
            }
        }
        String result = cleaned.toString().trim();
        if (result.isEmpty()) {
            return "file." + fallbackExt;
        }
        if (result.length() > FileConstant.MAX_ORIGINAL_FILENAME_LENGTH) {
            result = result.substring(0, FileConstant.MAX_ORIGINAL_FILENAME_LENGTH);
        }
        return result;
    }

    private static String extractFilenameFromKey(String objectKey) {
        int slash = objectKey.lastIndexOf('/');
        String name = slash >= 0 ? objectKey.substring(slash + 1) : objectKey;
        return name.isBlank() ? "download" : name;
    }

    private static String extractExtension(String filename) {
        if (filename == null) {
            return "";
        }
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return "";
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private String buildPublicUrl(String objectKey) {
        WebAgentProperties.Minio minio = properties.getMinio();
        String serveBase = minio.getServeBaseUrl();
        if (serveBase != null && !serveBase.isBlank()) {
            return stripTrailingSlash(serveBase) + FileConstant.VIEW_PATH_PREFIX + objectKey;
        }
        String base = minio.getPublicBaseUrl();
        if (base == null || base.isBlank()) {
            base = stripTrailingSlash(minio.getEndpoint()) + "/" + minio.getBucket();
        }
        return stripTrailingSlash(base) + "/" + objectKey;
    }

    private String resolveObjectKey(String url) {
        WebAgentProperties.Minio minio = properties.getMinio();
        String serveBase = minio.getServeBaseUrl();
        if (serveBase != null && !serveBase.isBlank()) {
            String servePrefix = stripTrailingSlash(serveBase) + FileConstant.VIEW_PATH_PREFIX;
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

    private ObjectStorageManager requireStorage() {
        ObjectStorageManager manager = storageManagerProvider.getIfAvailable();
        if (manager == null) {
            throw BusinessException.of(ErrorCodeEnum.STORAGE_UNAVAILABLE);
        }
        return manager;
    }

    private static String stripTrailingSlash(String value) {
        if (value == null) {
            return "";
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
