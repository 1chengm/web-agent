package com.mcc.webagent.site.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.mcc.webagent.common.PgJsonbTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.Map;

/**
 * 产物记录表 {@code artifact} 数据持久化对象。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@TableName(value = "artifact", autoResultMap = true)
public class ArtifactDO {

    /**
     * 产物主键 ID。
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 所属用户 ID。
     */
    private Long userId;

    /**
     * 关联会话 ID。
     */
    private Long conversationId;

    /**
     * 关联轮次 ID。
     */
    private Long turnId;

    /**
     * 关联站点 ID（非站点产物为空）。
     */
    private Long siteId;

    /**
     * 产物类型编码。
     */
    private String kind;

    /**
     * 产物状态（GENERATING / READY / FAILED）。
     */
    private String status;

    /**
     * 产物展示标题。
     */
    private String title;

    /**
     * MinIO 存储桶名称。
     */
    private String bucket;

    /**
     * MinIO 对象键路径。
     */
    private String objectKey;

    /**
     * 归档文件名。
     */
    private String filename;

    /**
     * MIME 内容类型。
     */
    private String contentType;

    /**
     * 对象字节大小。
     */
    private Long sizeBytes;

    /**
     * 文件内容 SHA-256 摘要。
     */
    private String sha256;

    /**
     * 扩展元数据（JSONB 存储）。
     */
    @TableField(typeHandler = PgJsonbTypeHandler.class)
    private Map<String, Object> meta;

    /**
     * 创建时间。
     */
    private OffsetDateTime createdAt;
}
