package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 文档附件上传成功返回视图（对应 {@code POST /api/artifacts/upload}）。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ArtifactUploadVO {

    private Long artifactId;

    private String filename;

    private String contentType;

    private Long sizeBytes;

    private String url;
}
