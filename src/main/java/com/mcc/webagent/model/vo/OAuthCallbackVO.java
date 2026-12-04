package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 第三方 OAuth 回调处理结果视图对象。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class OAuthCallbackVO {

    /**
     * 授权动作：{@code LOGIN} 或 {@code BIND}。
     */
    private String action;

    /**
     * 安全校验后的站内相对跳转路径（默认 {@code "/"}）。
     */
    private String redirect;

    /**
     * 仅 {@code LOGIN} 模式下返回签发的 JWT 与用户信息；{@code BIND} 模式为 {@code null}。
     */
    private AuthVO auth;

    /**
     * 当前最新用户信息视图。
     */
    private UserVO user;
}
