package com.mcc.webagent.common.enums;

/**
 * 第三方 OAuth 授权动作枚举。
 *
 * @author web-agent
 * @since 2026-12-04
 */
public enum OAuthActionEnum {

    /**
     * 登录（含双验证自动合并或静默注册）。
     */
    LOGIN,

    /**
     * 已登录态绑定第三方账号。
     */
    BIND
}
