package com.mcc.webagent.strategy.oauth;

import com.mcc.webagent.common.enums.OAuthActionEnum;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 存入 Redis（{@code oauth:state:{state}}）的一次性 OAuth 授权上下文载荷。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class OAuthStatePayload {

    private OAuthActionEnum action;

    private String provider;

    /**
     * 仅 {@code action == BIND} 时保存发起绑定的当前用户 ID；{@code LOGIN} 时为 {@code null}。
     */
    private Long userId;

    /**
     * 已校验合法的站内相对跳转路径（默认 {@code "/"}）。
     */
    private String redirect;
}
