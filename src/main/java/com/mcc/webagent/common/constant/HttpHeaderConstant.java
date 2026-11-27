package com.mcc.webagent.common.constant;

/**
 * HTTP 请求头、响应头、Cookie 与 SSE 协议相关常量类。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public final class HttpHeaderConstant {

    /**
     * Bearer 认证请求头前缀。
     */
    public static final String BEARER_PREFIX = "Bearer ";

    /**
     * 默认认证 Cookie 名称。
     */
    public static final String DEFAULT_AUTH_COOKIE_NAME = "access_token";

    /**
     * Cookie 根路径。
     */
    public static final String COOKIE_ROOT_PATH = "/";

    /**
     * Cookie SameSite=Lax 策略值。
     */
    public static final String SAME_SITE_LAX = "Lax";

    /**
     * Nginx auth_request 透传的原始请求 URI 头。
     */
    public static final String X_ORIGINAL_URI = "X-Original-URI";

    /**
     * SSE 断线重连游标请求头。
     */
    public static final String LAST_EVENT_ID = "Last-Event-ID";

    /**
     * Nginx 禁用响应缓冲头名称。
     */
    public static final String X_ACCEL_BUFFERING = "X-Accel-Buffering";

    /**
     * Nginx 禁用响应缓冲头值。
     */
    public static final String X_ACCEL_BUFFERING_NO = "no";

    /**
     * 禁用缓存的 Cache-Control 响应头值。
     */
    public static final String NO_CACHE_HEADER_VALUE = "no-cache";

    /**
     * 静态带哈希资源的长期不可变缓存头值。
     */
    public static final String IMMUTABLE_CACHE_HEADER_VALUE = "public, max-age=31536000, immutable";

    /**
     * 内容安全策略响应头名称。
     */
    public static final String CONTENT_SECURITY_POLICY = "Content-Security-Policy";

    /**
     * 禁止浏览器 MIME 嗅探响应头名称。
     */
    public static final String X_CONTENT_TYPE_OPTIONS = "X-Content-Type-Options";

    /**
     * 禁止浏览器 MIME 嗅探响应头值。
     */
    public static final String X_CONTENT_TYPE_OPTIONS_NOSNIFF = "nosniff";

    /**
     * SSE 保持连接心跳注释文本。
     */
    public static final String SSE_HEARTBEAT_COMMENT = "heartbeat";

    private HttpHeaderConstant() {
    }
}
