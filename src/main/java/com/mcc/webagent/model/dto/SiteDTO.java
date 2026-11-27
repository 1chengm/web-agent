package com.mcc.webagent.model.dto;

import lombok.Data;

import java.time.OffsetDateTime;

/**
 * 站点元数据跨 Service 传输对象（隔离 {@code SitePO} 持久化实体）。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Data
public class SiteDTO {

    private Long id;
    private Long userId;
    private Long conversationId;
    private String title;
    private String workspaceRef;
    private Integer currentVersion;
    private Integer previewVersion;
    private String status;
    private OffsetDateTime lastBuildAt;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
