package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 单个可选模型条目视图对象。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AvailableModelOptionVO {

    /**
     * 模型唯一引用（{@code "platform"} 或 {@code "provider:{providerId}:{modelId}"}）。
     */
    private String modelRef;

    private String modelId;

    private String label;

    private String protocol;

    private boolean platformManaged;

    private boolean supportsThinking;
}
