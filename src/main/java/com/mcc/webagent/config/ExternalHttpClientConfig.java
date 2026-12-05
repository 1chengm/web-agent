package com.mcc.webagent.config;

import com.mcc.webagent.rpc.http.RetryableExternalHttpException;
import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryListener;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.core.retry.Retryable;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * 外部防腐层（{@code rpc.http}）通用 HTTP、WebSocket 客户端与 Spring 7 原生重试模板 Bean 配置。
 * 统一管理连接超时、禁止自动重定向以及默认“首次 1 次 + 重试 2 次 = 共 3 次”的指数退避重试策略。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Slf4j
@Configuration
public class ExternalHttpClientConfig {

    /**
     * 默认外部请求最大重试次数（首次请求 1 次 + 重试 2 次 = 总共 3 次）。
     */
    public static final long DEFAULT_MAX_RETRIES = 2L;

    @Bean("externalHttpClient")
    public HttpClient externalHttpClient(WebAgentProperties properties) {
        int timeoutSeconds = properties != null && properties.getOauth() != null
                ? Math.max(3, properties.getOauth().getTimeoutSeconds())
                : 15;
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(timeoutSeconds))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Bean("externalRestClient")
    public RestClient externalRestClient() {
        return RestClient.create();
    }

    /**
     * 共享 OkHttp 客户端 Bean（供 QQ 开放平台 WebSocket Gateway 长连接使用；{@code readTimeout = 0} 防止长连接空闲断连）。
     */
    @Bean("externalOkHttpClient")
    public OkHttpClient externalOkHttpClient(WebAgentProperties properties) {
        int timeoutSeconds = properties != null && properties.getOauth() != null
                ? Math.max(5, properties.getOauth().getTimeoutSeconds())
                : 15;
        return new OkHttpClient.Builder()
                .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .writeTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .readTimeout(0L, TimeUnit.MILLISECONDS)
                .pingInterval(30L, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build();
    }

    /**
     * 通用外部 HTTP 请求重试模板（Spring 7 原生 {@link RetryTemplate}）：
     * 首次 1 次 + 重试 2 次 = 共 3 次；指数退避 1s → 2s（带 ±250ms 抖动），仅重试 429/408/5xx 及临时 IO/超时异常。
     */
    @Bean("externalHttpRetryTemplate")
    public RetryTemplate externalHttpRetryTemplate() {
        return buildRetryTemplate(
                "external-http",
                DEFAULT_MAX_RETRIES,
                Duration.ofSeconds(1),
                2.0,
                Duration.ofMillis(250),
                Duration.ofSeconds(10));
    }

    /**
     * AI 生图与图片下载专用重试模板（Spring 7 原生 {@link RetryTemplate}）：
     * 首次 1 次 + 重试 2 次 = 共 3 次；指数退避 3s → 6s（带 ±750ms 抖动），适配百炼生图 RPM/并发限流恢复窗口。
     */
    @Bean("imageGenRetryTemplate")
    public RetryTemplate imageGenRetryTemplate() {
        return buildRetryTemplate(
                "ppt-image-gen",
                DEFAULT_MAX_RETRIES,
                Duration.ofSeconds(3),
                2.0,
                Duration.ofMillis(750),
                Duration.ofSeconds(15));
    }

    /**
     * 构造带统一日志监听的 Spring 7 原生 {@link RetryTemplate}。
     */
    public static RetryTemplate buildRetryTemplate(
            String scope,
            long maxRetries,
            Duration initialDelay,
            double multiplier,
            Duration jitter,
            Duration maxDelay) {
        RetryPolicy policy = RetryPolicy.builder()
                .maxRetries(maxRetries)
                .delay(initialDelay)
                .multiplier(multiplier)
                .jitter(jitter)
                .maxDelay(maxDelay)
                .includes(RetryableExternalHttpException.class, IOException.class)
                .build();
        RetryTemplate template = new RetryTemplate(policy);
        template.setRetryListener(new RetryListener() {
            @Override
            public void onRetryFailure(RetryPolicy p, Retryable<?> retryable, Throwable throwable) {
                log.warn("[{}] 外部请求瞬态失败，准备按指数退避重试：op={}, err={}",
                        scope, retryable.getName(), throwable.getMessage());
            }

            @Override
            public void onRetryPolicyExhaustion(RetryPolicy p, Retryable<?> retryable, RetryException exception) {
                Throwable last = exception.getLastException();
                log.warn("[{}] 外部请求重试耗尽（已重试 {} 次）：op={}, lastErr={}",
                        scope, exception.getRetryCount(), retryable.getName(),
                        last != null ? last.getMessage() : exception.getMessage());
            }
        });
        return template;
    }
}
