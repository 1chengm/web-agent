package com.mcc.webagent.model.vo;

import lombok.Data;

import java.time.OffsetDateTime;

/**
 * 站点历史部署版本视图对象，由 {@code DeployVersionPO} 属性拷贝生成。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class DeployVersionVO {

    /**
     * 版本记录主键 ID。
     */
    private Long id;

    /**
     * 所属站点 ID。
     */
    private Long siteId;

    /**
     * 触发构建的轮次 ID。
     */
    private Long turnId;

    /**
     * 单调递增版本号。
     */
    private Integer version;

    /**
     * dist 产物确定性 SHA-256 哈希。
     */
    private String contentHash;

    /**
     * 版本状态编码。
     */
    private String status;

    /**
     * dist 构建产物文件数。
     */
    private Integer fileCount;

    /**
     * dist 解压后总字节数。
     */
    private Long sizeBytes;

    /**
     * 不可变预演预览地址。
     */
    private String previewUrl;

    /**
     * 构建或校验失败错误信息。
     */
    private String errorMsg;

    /**
     * 创建时间。
     */
    private OffsetDateTime createdAt;

    /**
     * 发布上线激活时间。
     */
    private OffsetDateTime activatedAt;
}
