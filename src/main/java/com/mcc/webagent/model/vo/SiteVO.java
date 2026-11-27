package com.mcc.webagent.model.vo;

import lombok.Data;

import java.time.OffsetDateTime;

/**
 * 站点元数据响应视图对象，由 {@code SitePO} 属性拷贝生成。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class SiteVO {

    /**
     * 站点主键 ID。
     */
    private Long id;

    /**
     * 所属用户 ID。
     */
    private Long userId;

    /**
     * 绑定的会话 ID。
     */
    private Long conversationId;

    /**
     * 站点展示标题。
     */
    private String title;

    /**
     * 沙箱隔离工作空间键。
     */
    private String workspaceRef;

    /**
     * 当前已发布上线的版本号。
     */
    private Integer currentVersion;

    /**
     * 最新预演版本号。
     */
    private Integer previewVersion;

    /**
     * 站点生命周期状态编码。
     */
    private String status;

    /**
     * 线上访问地址（未发布时为 {@code null}）。
     */
    private String publishUrl;

    /**
     * 最新预演预览地址（未构建时为 {@code null}）。
     */
    private String previewUrl;

    /**
     * 最近构建完成时间。
     */
    private OffsetDateTime lastBuildAt;

    /**
     * 创建时间。
     */
    private OffsetDateTime createdAt;

    /**
     * 最后更新时间。
     */
    private OffsetDateTime updatedAt;
}
