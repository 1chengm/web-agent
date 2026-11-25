package com.mcc.webagent.site;

import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.errors.ErrorResponseException;
import io.minio.errors.MinioException;

import java.io.InputStream;
import java.util.Objects;

public class MinioObjectStorageAdapter implements ObjectStoragePort {

    private static final long UNKNOWN_LENGTH_PART_SIZE = 5L * 1024 * 1024;

    private final MinioClient minioClient;

    public MinioObjectStorageAdapter(MinioClient minioClient) {
        this.minioClient = Objects.requireNonNull(minioClient, "minioClient must not be null");
    }

    @Override
    public void ensureBucket(String bucket) {
        requireNonBlank(bucket, "bucket");
        try {
            boolean found = minioClient.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
            if (!found) {
                minioClient.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
            }
        } catch (MinioException | IllegalArgumentException e) {
            throw new StorageException("Failed to ensure bucket: " + bucket, e);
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
        } catch (MinioException | IllegalArgumentException e) {
            throw new StorageException("Failed to put object " + bucket + "/" + objectKey, e);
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
        } catch (MinioException | IllegalArgumentException e) {
            throw new StorageException("Failed to put bytes " + bucket + "/" + objectKey, e);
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
        } catch (MinioException | IllegalArgumentException e) {
            throw new StorageException("Failed to get object " + bucket + "/" + objectKey, e);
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
            throw new StorageException("Failed to stat object " + bucket + "/" + objectKey, e);
        } catch (MinioException | IllegalArgumentException e) {
            throw new StorageException("Failed to stat object " + bucket + "/" + objectKey, e);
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
        } catch (MinioException | IllegalArgumentException e) {
            throw new StorageException("Failed to delete object " + bucket + "/" + objectKey, e);
        }
    }

    private static String requireNonBlank(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new StorageException(fieldName + " must not be null or blank");
        }
        return value;
    }

    private static <T> T requireNonNull(T value, String fieldName) {
        if (value == null) {
            throw new StorageException(fieldName + " must not be null");
        }
        return value;
    }
}
