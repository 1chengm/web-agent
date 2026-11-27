package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 静态站点访问鉴权参数对象（用于 Nginx {@code auth_request} 与本地开发态静态服务复用）。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SiteAccessParam {

    /**
     * 原始请求 URI（如 {@code /sites/1/15/} 或 {@code /sites-preview/1/15/v2/}）。
     */
    private String originalUri;

    /**
     * 请求 Cookie 中携带的无状态 JWT 令牌（匿名访问可为空）。
     */
    private String cookieToken;
}
