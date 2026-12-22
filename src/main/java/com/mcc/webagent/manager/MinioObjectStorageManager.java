package com.mcc.webagent.manager;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.errors.ErrorResponseException;
import io.minio.errors.MinioException;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

import java.io.InputStream;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 MinIO SDK 的 {@link ObjectStorageManager} 默认实现（兼容本地开发）：
 * 内聚默认存储桶名与按桶名去重的懒建桶逻辑，所有底层异常统一收口为 {@link BusinessException}。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@RequiredArgsConstructor
public class MinioObjectStorageManager implements ObjectStorageManager {

    private static final long UNKNOWN_LENGTH_PART_SIZE = 5L * 1024 * 1024;

    @NonNull
    private final MinioClient minioClient;
    private final String defaultBucket;
    private final Set<String> ensuredBuckets = ConcurrentHashMap.newKeySet();

    public MinioObjectStorageManager(MinioClient minioClient) {
        this(minioClient, "");
    }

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
            boolean found = minioClient.bucketExists(BucketExistsArgs.builder().bucket(resolved).build());
            if (!found) {
                minioClient.makeBucket(MakeBucketArgs.builder().bucket(resolved).build());
            }
        } catch (IllegalArgumentException e) {
            ensuredBuckets.remove(resolved);
            throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "Invalid bucket: " + resolved, e);
        } catch (MinioException e) {
            ensuredBuckets.remove(resolved);
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to ensure bucket: " + resolved, e);
        }
    }

    @Override
    public void putObject(String bucket, String objectKey, InputStream data, long sizeBytes, String contentType) {
        String resolvedBucket = resolveBucket(bucket);
        requireNonBlank(objectKey, "objectKey");
        requireNonNull(data, "data");
        ensureBucket(resolvedBucket);
        try {
            PutObjectArgs.Builder builder = PutObjectArgs.builder()
                    .bucket(resolvedBucket)
                    .object(objectKey);
            if (sizeBytes >= 0) {
                builder.stream(data, sizeBytes, -1L);
            } else {
                builder.stream(data, -1L, UNKNOWN_LENGTH_PART_SIZE);
            }
            if (contentType != null && !contentType.isBlank()) {
                builder.contentType(contentType);
            }
            minioClient.putObject(builder.build());
        } catch (IllegalArgumentException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.INVALID_PARAM, "Invalid putObject args " + resolvedBucket + "/" + objectKey, e);
        } catch (MinioException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to put object " + resolvedBucket + "/" + objectKey, e);
        }
    }

    @Override
    public void putBytes(String bucket, String objectKey, byte[] data, String contentType) {
        String resolvedBucket = resolveBucket(bucket);
        requireNonBlank(objectKey, "objectKey");
        requireNonNull(data, "data");
        ensureBucket(resolvedBucket);
        try {
            PutObjectArgs.Builder builder = PutObjectArgs.builder()
                    .bucket(resolvedBucket)
                    .object(objectKey)
                    .data(data, data.length);
            if (contentType != null && !contentType.isBlank()) {
                builder.contentType(contentType);
            }
            minioClient.putObject(builder.build());
        } catch (IllegalArgumentException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.INVALID_PARAM, "Invalid putBytes args " + resolvedBucket + "/" + objectKey, e);
        } catch (MinioException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to put bytes " + resolvedBucket + "/" + objectKey, e);
        }
    }

    @Override
    public InputStream getObject(String bucket, String objectKey) {
        String resolvedBucket = resolveBucket(bucket);
        requireNonBlank(objectKey, "objectKey");
        try {
            return minioClient.getObject(GetObjectArgs.builder()
                    .bucket(resolvedBucket)
                    .object(objectKey)
                    .build());
        } catch (IllegalArgumentException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.INVALID_PARAM, "Invalid getObject args " + resolvedBucket + "/" + objectKey, e);
        } catch (MinioException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to get object " + resolvedBucket + "/" + objectKey, e);
        }
    }

    @Override
    public boolean exists(String bucket, String objectKey) {
        String resolvedBucket = resolveBucket(bucket);
        requireNonBlank(objectKey, "objectKey");
        try {
            minioClient.statObject(StatObjectArgs.builder()
                    .bucket(resolvedBucket)
                    .object(objectKey)
                    .build());
            return true;
        } catch (ErrorResponseException e) {
            String code = e.errorResponse() != null ? e.errorResponse().code() : null;
            if ("NoSuchKey".equals(code) || "NoSuchBucket".equals(code)
                    || (e.response() != null && e.response().code() == 404)) {
                return false;
            }
            throw BusinessException.of(
                    ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to stat object " + resolvedBucket + "/" + objectKey, e);
        } catch (IllegalArgumentException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.INVALID_PARAM, "Invalid statObject args " + resolvedBucket + "/" + objectKey, e);
        } catch (MinioException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to stat object " + resolvedBucket + "/" + objectKey, e);
        }
    }

    @Override
    public void deleteObject(String bucket, String objectKey) {
        String resolvedBucket = resolveBucket(bucket);
        requireNonBlank(objectKey, "objectKey");
        try {
            minioClient.removeObject(RemoveObjectArgs.builder()
                    .bucket(resolvedBucket)
                    .object(objectKey)
                    .build());
        } catch (IllegalArgumentException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.INVALID_PARAM, "Invalid deleteObject args " + resolvedBucket + "/" + objectKey, e);
        } catch (MinioException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to delete object " + resolvedBucket + "/" + objectKey, e);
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
