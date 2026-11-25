package com.mcc.webagent.site.dto;

import lombok.Data;

/**
 * 站点版本回滚请求 DTO。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class RollbackSiteDTO {

    /**
     * 目标回滚历史版本号。
     */
    private Integer version;
}
