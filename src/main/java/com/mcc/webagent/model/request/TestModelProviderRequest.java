package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 探测自定义模型供应商连通性请求入参（支持已保存供应商或未保存表单即时探测）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
public class TestModelProviderRequest {

    /**
     * 可选：已保存供应商 ID（传该值且未传新 apiKey 时使用库中解密密钥）。
     */
    private Long providerId;

    private String protocol;

    private String baseUrl;

    private String apiKey;

    private String modelId;
}
