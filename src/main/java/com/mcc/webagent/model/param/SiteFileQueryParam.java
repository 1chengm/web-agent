package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 站点单文件源码读取查询参数对象。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SiteFileQueryParam {

    /**
     * 当前认证用户主键 ID。
     */
    private Long userId;

    /**
     * 目标站点主键 ID。
     */
    private Long siteId;

    /**
     * 目标版本号。
     */
    private Integer version;

    /**
     * 源码相对文件路径。
     */
    private String path;
}
