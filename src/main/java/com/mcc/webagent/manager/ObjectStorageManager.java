package com.mcc.webagent.manager;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Duration;
import java.util.Optional;

/**
 * 底层对象存储（阿里云 OSS / MinIO）通用能力管理器接口：
 * 默认桶名与建桶细节由实现类内聚管理，业务层仅需传递 {@code objectKey}；
 * 带 {@code bucket} 参数的重载仅用于兼容历史多桶记录读取。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public interface ObjectStorageManager {

    /**
     * 当前对象存储是否已配置且可用（未配置凭据时兜底实现返回 {@code false}）。
     */
    default boolean isAvailable() {
        return true;
    }

    /**
     * 当前对象存储实例绑定的默认存储桶名称（供持久化记录桶元信息）。
     */
    default String defaultBucket() {
        return "";
    }

    /**
     * 确保存储桶存在，若不存在则自动创建。
     */
    void ensureBucket(String bucket);

    /**
     * 向默认桶流式写入对象。
     */
    default void putObject(String objectKey, InputStream data, long sizeBytes, String contentType) {
        putObject(defaultBucket(), objectKey, data, sizeBytes, contentType);
    }

    /**
     * 流式写入对象。
     */
    void putObject(String bucket, String objectKey, InputStream data, long sizeBytes, String contentType);

    /**
     * 将字节数组直接写入默认桶。
     */
    default void putBytes(String objectKey, byte[] data, String contentType) {
        putBytes(defaultBucket(), objectKey, data, contentType);
    }

    /**
     * 将字节数组直接写入对象存储。
     */
    default void putBytes(String bucket, String objectKey, byte[] data, String contentType) {
        putObject(bucket, objectKey, new ByteArrayInputStream(data), data.length, contentType);
    }

    /**
     * 从默认桶流式读取对象内容（调用方负责关闭返回的输入流）。
     */
    default InputStream getObject(String objectKey) {
        return getObject(defaultBucket(), objectKey);
    }

    /**
     * 流式读取对象内容（{@code bucket} 为空时自动回退 {@link #defaultBucket()}）。
     */
    InputStream getObject(String bucket, String objectKey);

    /**
     * 检查默认桶中对象是否存在。
     */
    default boolean exists(String objectKey) {
        return exists(defaultBucket(), objectKey);
    }

    /**
     * 检查指定桶中对象是否存在。
     */
    boolean exists(String bucket, String objectKey);

    /**
     * 删除默认桶中指定对象。
     */
    default void deleteObject(String objectKey) {
        deleteObject(defaultBucket(), objectKey);
    }

    /**
     * 删除指定桶中对象。
     */
    void deleteObject(String bucket, String objectKey);

    /**
     * 为默认桶对象生成短期只读预签名下载 URL。
     */
    default Optional<String> presignGetUrl(String objectKey, Duration ttl) {
        return presignGetUrl(defaultBucket(), objectKey, ttl);
    }

    /**
     * 生成短期只读预签名下载 URL（供 Docker / AgentRun 沙箱直接 {@code curl} 拉取附件，绕过后端 JVM 内存与带宽）。
     * 未启用云对象存储预签名能力时返回 {@link Optional#empty()}，调用方自动回退为内存上传。
     */
    default Optional<String> presignGetUrl(String bucket, String objectKey, Duration ttl) {
        return Optional.empty();
    }
}
