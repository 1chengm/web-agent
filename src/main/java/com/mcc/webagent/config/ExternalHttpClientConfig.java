package com.mcc.webagent.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * 外部防腐层（{@code rpc.http}）通用 HTTP 客户端 Bean 配置。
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
}
