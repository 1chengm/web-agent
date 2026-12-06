package com.mcc.webagent.manager;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

/**
 * 底层对象存储（S3 / MinIO）通用能力管理器接口。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public interface ObjectStorageManager {

    /**
     * 当前对象存储是否已配置且可用（未配置 MinIO 凭据时兜底实现返回 {@code false}）。
     */
    default boolean isAvailable() {
        return true;
    }

    /**
     * 确保存储桶存在，若不存在则自动创建。
     *
     * @param bucket 存储桶名称
     */
    void ensureBucket(String bucket);

    /**
     * 流式写入对象。
     *
     * @param bucket      存储桶名称
     * @param objectKey   对象键
     * @param data        数据流
     * @param sizeBytes   已知字节长度（未知时传 -1）
     * @param contentType MIME 类型
     */
    void putObject(String bucket, String objectKey, InputStream data, long sizeBytes, String contentType);

    /**
     * 将字节数组直接写入对象存储。
     *
     * @param bucket      存储桶名称
     * @param objectKey   对象键
     * @param data        字节数组
     * @param contentType MIME 类型
     */
    default void putBytes(String bucket, String objectKey, byte[] data, String contentType) {
        putObject(bucket, objectKey, new ByteArrayInputStream(data), data.length, contentType);
    }

    /**
     * 流式读取对象内容（调用方负责关闭返回的输入流）。
     *
     * @param bucket    存储桶名称
     * @param objectKey 对象键
     * @return 对象内容输入流
     */
    InputStream getObject(String bucket, String objectKey);

    /**
     * 检查对象是否存在。
     *
     * @param bucket    存储桶名称
     * @param objectKey 对象键
     * @return 存在返回 {@code true}
     */
    boolean exists(String bucket, String objectKey);

    /**
     * 删除指定对象。
     *
     * @param bucket    存储桶名称
     * @param objectKey 对象键
     */
    void deleteObject(String bucket, String objectKey);
}
