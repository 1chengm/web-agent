package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 站点发布上线或版本回滚结果视图对象。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class PublishResultVO {

    /**
     * 站点主键 ID。
     */
    private Long siteId;

    /**
     * 切换后的线上生效版本号。
     */
    private Integer currentVersion;

    /**
     * 线上站点访问地址。
     */
    private String publishUrl;
}
