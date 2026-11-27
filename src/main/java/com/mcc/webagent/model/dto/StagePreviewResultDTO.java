package com.mcc.webagent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 不可变预览版本落盘结果传输对象。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class StagePreviewResultDTO {

    private Long siteId;
    private int version;
    private Long artifactId;
    private Long srcArtifactId;
    private String title;
    private String previewUrl;
    private String contentHash;
    private int fileCount;
    private long sizeBytes;
}
