package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;

/**
 * 通用 Task 工作区交付文件产物视图对象（用于刷新恢复、消息流卡片与右侧 {@code FileArtifactCanvas}）。
 *
 * @author web-agent
 * @since 2026-12-19
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WorkspaceFileArtifactVO {

    private Long artifactId;
    private String title;
    private String filename;
    private String sourcePath;
    private String contentType;
    private Long sizeBytes;
    private String extension;
    private String previewMode;
    private String description;
    private String previewUrl;
    private String downloadUrl;
    private OffsetDateTime createdAt;
}
