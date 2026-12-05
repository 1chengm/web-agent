package com.mcc.webagent.config;

import okhttp3.OkHttpClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * 外部防腐层（{@code rpc.http}）通用 HTTP 与 WebSocket 客户端 Bean 配置。
 * 统一管理连接超时与禁止自动重定向策略，避免业务类手工构造或重复创建客户端。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Configuration
public class ExternalHttpClientConfig {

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
}
