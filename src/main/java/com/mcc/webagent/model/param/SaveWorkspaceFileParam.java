package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 工作区交付文件落库与 MinIO 归档参数对象。
 *
 * @author web-agent
 * @since 2026-12-19
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SaveWorkspaceFileParam {

    private Long userId;
    private Long conversationId;
    private Long turnId;
    private String sourcePath;
    private String filename;
    private String title;
    private String description;
    private String contentType;
    private String extension;
    private String previewMode;
    private byte[] content;
}
