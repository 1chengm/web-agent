package com.mcc.webagent.site.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * 站点部署版本表 {@code deploy_version} 数据持久化对象。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@TableName("deploy_version")
public class DeployVersionDO {

    /**
     * 版本记录主键 ID。
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 所属站点 ID。
     */
    private Long siteId;

    /**
     * 所属用户 ID。
     */
    private Long userId;

    /**
     * 触发构建的轮次 ID。
     */
    private Long turnId;

    /**
     * 单调递增版本号（对应目录 {@code v{n}}）。
     */
    private Integer version;

    /**
     * dist 产物目录确定性 SHA-256 内容哈希。
     */
    private String contentHash;

    /**
     * 版本状态（PENDING / PREVIEW / ACTIVE / FAILED / ROLLED_BACK）。
     */
    private String status;

    /**
     * dist 构建产物文件数。
     */
    private Integer fileCount;

    /**
     * dist 解压后总字节大小。
     */
    private Long sizeBytes;

    /**
     * 关联的 {@code site_dist} 产物主键 ID。
     */
    private Long artifactId;

    /**
     * 关联的 {@code site_src} 源码归档产物主键 ID。
     */
    private Long srcArtifactId;

    /**
     * 构建或校验失败时的错误信息。
     */
    private String errorMsg;

    /**
     * 创建时间。
     */
    private OffsetDateTime createdAt;

    /**
     * 最近一次激活上线时间。
     */
    private OffsetDateTime activatedAt;
}
