package com.mcc.webagent.model.vo;

import lombok.Data;

/**
 * 通用文件上传响应视图对象：返回可直接用于页面展示与持久化的完整访问 URL 及文件元数据。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class FileUploadVO {

    /**
     * 对象存储中的相对对象键（如 {@code avatars/20261127/uuid.png}）。
     */
    private String objectKey;

    /**
     * 完整访问 URL（带协议、主机与路径）。
     */
    private String url;

    /**
     * 文件 MIME 类型。
     */
    private String contentType;

    /**
     * 文件字节大小。
     */
    private Long size;

    /**
     * 脱敏清理后的原始文件名（不含路径信息）。
     */
    private String originalFilename;
}
