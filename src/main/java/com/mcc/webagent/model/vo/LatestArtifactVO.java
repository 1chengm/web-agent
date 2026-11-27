package com.mcc.webagent.model.vo;

import lombok.Data;

import java.util.Map;

/**
 * 最新画布产物摘要视图对象，附着于 {@code GET /api/chat/conversations/{id}} 响应中。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class LatestArtifactVO {

    /**
     * 产物主键 ID。
     */
    private Long id;

    /**
     * 产物主键别名（兼容前端与 E2E 协议）。
     */
    private Long artifactId;

    /**
     * 画布产物类型编码（如 {@code web_app}）。
     */
    private String kind;

    /**
     * 产物状态编码（如 {@code READY}）。
     */
    private String status;

    /**
     * 产物展示标题。
     */
    private String title;

    /**
     * 关联站点 ID。
     */
    private Long siteId;

    /**
     * 对应版本号。
     */
    private Integer version;

    /**
     * 不可变预演预览地址。
     */
    private String previewUrl;

    /**
     * 下载地址（预留用于非站点类产物）。
     */
    private String downloadUrl;

    /**
     * 非空扩展元数据映射表。
     */
    private Map<String, Object> meta;
}
