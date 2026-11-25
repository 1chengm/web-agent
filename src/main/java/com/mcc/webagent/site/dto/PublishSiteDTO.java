package com.mcc.webagent.site.dto;

import lombok.Data;

/**
 * 站点发布上线请求 DTO。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
public class PublishSiteDTO {

    /**
     * 目标发布版本号；为空时默认发布最新预演版本。
     */
    private Integer version;
}
