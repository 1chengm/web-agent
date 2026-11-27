package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 站点版本维度通用查询与操作参数对象（复用于源码树、源码 ZIP 下载、发布与回滚）。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SiteVersionParam {

    /**
     * 当前认证用户主键 ID。
     */
    private Long userId;

    /**
     * 目标站点主键 ID。
     */
    private Long siteId;

    /**
     * 目标版本号（发布场景可为空，其余场景必填正整数）。
     */
    private Integer version;
}
