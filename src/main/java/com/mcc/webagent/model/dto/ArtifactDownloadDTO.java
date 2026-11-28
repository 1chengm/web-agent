package com.mcc.webagent.model.dto;

import java.io.InputStream;

/**
 * 通用产物二进制下载传输对象。
 *
 * @param artifactId  产物主键 ID
 * @param filename    建议下载文件名
 * @param contentType MIME 类型
 * @param sizeBytes   对象字节数（可空）
 * @param stream      对象内容流（调用方负责消费关闭）
 * @author web-agent
 * @since 2026-11-28
 */
public record ArtifactDownloadDTO(
        Long artifactId,
        String filename,
        String contentType,
        Long sizeBytes,
        InputStream stream) {
}
