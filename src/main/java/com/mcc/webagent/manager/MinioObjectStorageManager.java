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

/**
 * 基于 MinIO SDK 的 {@link ObjectStorageManager} 默认实现。
 * 所有存储层参数错误与底层调用异常统一收口为 {@link BusinessException}。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@RequiredArgsConstructor
public class MinioObjectStorageManager implements ObjectStorageManager {

    private static final long UNKNOWN_LENGTH_PART_SIZE = 5L * 1024 * 1024;

    @NonNull
    private final MinioClient minioClient;

    @Override
    public void ensureBucket(String bucket) {
        requireNonBlank(bucket, "bucket");
        try {
            boolean found = minioClient.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
            if (!found) {
                minioClient.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
            }
        } catch (IllegalArgumentException e) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "Invalid bucket: " + bucket, e);
        } catch (MinioException e) {
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to ensure bucket: " + bucket, e);
        }
    }

    @Override
    public void putObject(String bucket, String objectKey, InputStream data, long sizeBytes, String contentType) {
        requireNonBlank(bucket, "bucket");
        requireNonBlank(objectKey, "objectKey");
        requireNonNull(data, "data");
        try {
            PutObjectArgs.Builder builder = PutObjectArgs.builder()
                    .bucket(bucket)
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
                    ErrorCodeEnum.INVALID_PARAM, "Invalid putObject args " + bucket + "/" + objectKey, e);
        } catch (MinioException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to put object " + bucket + "/" + objectKey, e);
        }
    }

    @Override
    public void putBytes(String bucket, String objectKey, byte[] data, String contentType) {
        requireNonBlank(bucket, "bucket");
        requireNonBlank(objectKey, "objectKey");
        requireNonNull(data, "data");
        try {
            PutObjectArgs.Builder builder = PutObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .data(data, data.length);
            if (contentType != null && !contentType.isBlank()) {
                builder.contentType(contentType);
            }
            minioClient.putObject(builder.build());
        } catch (IllegalArgumentException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.INVALID_PARAM, "Invalid putBytes args " + bucket + "/" + objectKey, e);
        } catch (MinioException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to put bytes " + bucket + "/" + objectKey, e);
        }
    }

    @Override
    public InputStream getObject(String bucket, String objectKey) {
        requireNonBlank(bucket, "bucket");
        requireNonBlank(objectKey, "objectKey");
        try {
            return minioClient.getObject(GetObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .build());
        } catch (IllegalArgumentException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.INVALID_PARAM, "Invalid getObject args " + bucket + "/" + objectKey, e);
        } catch (MinioException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to get object " + bucket + "/" + objectKey, e);
        }
    }

    @Override
    public boolean exists(String bucket, String objectKey) {
        requireNonBlank(bucket, "bucket");
        requireNonBlank(objectKey, "objectKey");
        try {
            minioClient.statObject(StatObjectArgs.builder()
                    .bucket(bucket)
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
                    ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to stat object " + bucket + "/" + objectKey, e);
        } catch (IllegalArgumentException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.INVALID_PARAM, "Invalid statObject args " + bucket + "/" + objectKey, e);
        } catch (MinioException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to stat object " + bucket + "/" + objectKey, e);
        }
    }

    @Override
    public void deleteObject(String bucket, String objectKey) {
        requireNonBlank(bucket, "bucket");
        requireNonBlank(objectKey, "objectKey");
        try {
            minioClient.removeObject(RemoveObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .build());
        } catch (IllegalArgumentException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.INVALID_PARAM, "Invalid deleteObject args " + bucket + "/" + objectKey, e);
        } catch (MinioException e) {
            throw BusinessException.of(
                    ErrorCodeEnum.THIRD_PARTY_ERROR, "Failed to delete object " + bucket + "/" + objectKey, e);
        }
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
