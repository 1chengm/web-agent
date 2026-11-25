package com.mcc.webagent.site.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * 静态站点表 {@code site} 数据持久化对象。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@TableName("site")
public class SiteDO {

    /**
     * 站点主键 ID。
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 所属用户 ID。
     */
    private Long userId;

    /**
     * 绑定的 {@code web_app} 会话 ID。
     */
    private Long conversationId;

    /**
     * 站点展示标题。
     */
    private String title;

    /**
     * 沙箱隔离工作空间键（格式：{@code webapp:site-{id}}）。
     */
    private String workspaceRef;

    /**
     * 当前已发布上线的版本号（{@code current} 指向的版本）。
     */
    private Integer currentVersion;

    /**
     * 最新落盘的不可变预演版本号。
     */
    private Integer previewVersion;

    /**
     * 站点生命周期状态（EMPTY / BUILDING / READY / FAILED）。
     */
    private String status;

    /**
     * 最近一次构建成功时间。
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
