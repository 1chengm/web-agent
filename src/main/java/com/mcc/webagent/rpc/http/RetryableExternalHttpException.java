package com.mcc.webagent.rpc.http;

/**
 * 可重试的外部 HTTP 瞬态异常（用于触发 Spring 7 原生 {@code RetryTemplate} 指数退避重试）。
 * 仅用于明确属于瞬态故障的场景（如 {@code 429} 限流、{@code 408} 超时、{@code 5xx} 服务端异常）。
 *
 * @author web-agent
 * @since 2026-12-06
 */
public class RetryableExternalHttpException extends RuntimeException {

    private final int statusCode;

    public RetryableExternalHttpException(int statusCode, String message) {
        super(message);
        this.statusCode = statusCode;
    }

    public RetryableExternalHttpException(int statusCode, String message, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
    }

    public int getStatusCode() {
        return statusCode;
    }

    /**
     * 判断 HTTP 状态码是否属于可重试的瞬态错误（408 / 429 / 5xx）。
     */
    public static boolean isRetryableStatus(int statusCode) {
        return statusCode == 408 || statusCode == 429 || (statusCode >= 500 && statusCode < 600);
    }
}
