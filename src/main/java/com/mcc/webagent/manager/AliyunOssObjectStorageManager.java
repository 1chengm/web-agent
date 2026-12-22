package com.mcc.webagent.manager;

import com.aliyun.oss.ClientException;
import com.aliyun.oss.HttpMethod;
import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSException;
import com.aliyun.oss.model.OSSObject;
import com.aliyun.oss.model.ObjectMetadata;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

import java.io.InputStream;
import java.net.URL;
import java.time.Duration;
import java.util.Date;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于阿里云官方 {@link OSS} SDK 的 {@link ObjectStorageManager} 实现：
 * 与 AgentScope 官方 {@code OssSnapshotSpec} 共享同一 {@link OSS} 客户端实例，
 * 内聚默认存储桶名，并支持为 Docker / AgentRun 沙箱生成短期只读预签名下载 URL。
 *
 * @author web-agent
 * @since 2026-12-22
 */
@RequiredArgsConstructor
public class AliyunOssObjectStorageManager implements ObjectStorageManager {

    private static final long MIN_PRESIGN_TTL_MS = 30_000L;

    @NonNull
    private final OSS ossClient;
    private final String defaultBucket;
    private final Set<String> ensuredBuckets = ConcurrentHashMap.newKeySet();

    @Override
    public String defaultBucket() {
        return defaultBucket != null ? defaultBucket : "";
    }

    @Override
    public void ensureBucket(String bucket) {
        String resolved = resolveBucket(bucket);
        if (!ensuredBuckets.add(resolved)) {
            return;
        }
        try {
            if (!ossClient.doesBucketExist(resolved)) {
                ossClient.createBucket(resolved);
            }
        } catch (OSSException | ClientException e) {
            ensuredBuckets.remove(resolved);
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to ensure OSS bucket: " + resolved, e);
        }
    }

    @Override
    public void putObject(String bucket, String objectKey, InputStream data, long sizeBytes, String contentType) {
        String resolvedBucket = resolveBucket(bucket);
        requireNonBlank(objectKey, "objectKey");
        requireNonNull(data, "data");
        try {
            ObjectMetadata metadata = new ObjectMetadata();
            if (sizeBytes >= 0) {
                metadata.setContentLength(sizeBytes);
            }
            if (contentType != null && !contentType.isBlank()) {
                metadata.setContentType(contentType);
            }
            ossClient.putObject(resolvedBucket, objectKey, data, metadata);
        } catch (OSSException | ClientException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to put OSS object " + resolvedBucket + "/" + objectKey, e);
        }
    }

    @Override
    public InputStream getObject(String bucket, String objectKey) {
        String resolvedBucket = resolveBucket(bucket);
        requireNonBlank(objectKey, "objectKey");
        try {
            OSSObject object = ossClient.getObject(resolvedBucket, objectKey);
            return object != null ? object.getObjectContent() : InputStream.nullInputStream();
        } catch (OSSException | ClientException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to get OSS object " + resolvedBucket + "/" + objectKey, e);
        }
    }

    @Override
    public boolean exists(String bucket, String objectKey) {
        String resolvedBucket = resolveBucket(bucket);
        requireNonBlank(objectKey, "objectKey");
        try {
            return ossClient.doesObjectExist(resolvedBucket, objectKey);
        } catch (OSSException | ClientException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to check OSS object " + resolvedBucket + "/" + objectKey, e);
        }
    }

    @Override
    public void deleteObject(String bucket, String objectKey) {
        String resolvedBucket = resolveBucket(bucket);
        requireNonBlank(objectKey, "objectKey");
        try {
            ossClient.deleteObject(resolvedBucket, objectKey);
        } catch (OSSException | ClientException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to delete OSS object " + resolvedBucket + "/" + objectKey, e);
        }
    }

    @Override
    public Optional<String> presignGetUrl(String bucket, String objectKey, Duration ttl) {
        String resolvedBucket = resolveBucket(bucket);
        requireNonBlank(objectKey, "objectKey");
        long ttlMs = ttl != null ? Math.max(MIN_PRESIGN_TTL_MS, ttl.toMillis()) : 180_000L;
        Date expiration = new Date(System.currentTimeMillis() + ttlMs);
        try {
            URL url = ossClient.generatePresignedUrl(resolvedBucket, objectKey, expiration, HttpMethod.GET);
            return Optional.ofNullable(url).map(URL::toString);
        } catch (OSSException | ClientException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to presign OSS object " + resolvedBucket + "/" + objectKey, e);
        }
    }

    private String resolveBucket(String bucket) {
        if (bucket != null && !bucket.isBlank()) {
            return bucket.trim();
        }
        return requireNonBlank(defaultBucket, "bucket");
    }

    private static String requireNonBlank(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw BusinessException.badRequest(fieldName + " must not be null or blank");
        }
        return value;
    }

    private static <T> T requireNonNull(T value, String fieldName) {
        if (value == null) {
            throw BusinessException.badRequest(fieldName + " must not be null");
        }
        return value;
    }
}
