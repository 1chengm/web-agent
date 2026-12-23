package com.mcc.webagent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 自定义模型供应商下的单个模型条目 DTO（纯 POJO，上下文窗口统一沿用默认 1M，无需用户手填）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProviderModelItemDTO {

    /**
     * 供应商 API 请求的模型标识（如 {@code deepseek-chat}、{@code claude-sonnet-4-5}）。
     */
    private String id;

    /**
     * 前端展示名称（留空时回退 {@code id}）。
     */
    private String label;

    /**
     * 是否支持深度思考开关（默认 {@code false}）。
     */
    private Boolean supportsThinking;
}
