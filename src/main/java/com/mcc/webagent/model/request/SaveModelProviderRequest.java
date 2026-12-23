package com.mcc.webagent.model.request;

import com.mcc.webagent.model.dto.ProviderModelItemDTO;
import lombok.Data;

import java.util.List;

/**
 * 新增或编辑自定义模型供应商请求入参。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
public class SaveModelProviderRequest {

    /**
     * 编辑已有供应商时传入主键 ID；新增时留空。
     */
    private Long id;

    /**
     * 小写字母开头的供应商唯一标识（如 {@code acme-gateway}）。
     */
    private String providerCode;

    /**
     * 展示名称（如 {@code DeepSeek API}、{@code Magpie}）。
     */
    private String displayName;

    /**
     * API 协议：{@code OPENAI_COMPAT} 或 {@code ANTHROPIC}。
     */
    private String protocol;

    /**
     * 供应商 API 基础地址（仅允许公网 HTTPS）。
     */
    private String baseUrl;

    /**
     * API 密钥（新增必填；编辑留空表示保留原加密密钥不变）。
     */
    private String apiKey;

    /**
     * 该供应商下挂接的模型列表（至少 1 项，最多 50 项）。
     */
    private List<ProviderModelItemDTO> models;

    /**
     * 是否启用（默认 {@code true}）。
     */
    private Boolean enabled;
}
