package com.mcc.webagent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 站点版本操作通用传输对象（发布与回滚复用）。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SiteVersionDTO {

    /**
     * 目标版本号；发布场景为空时默认取最新预演版本，回滚场景必填正整数。
     */
    private Integer version;
}
