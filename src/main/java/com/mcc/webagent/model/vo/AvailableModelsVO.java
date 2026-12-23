package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * 供前端输入框模型选择器消费的可用模型分组视图对象。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AvailableModelsVO {

    /**
     * 当前用户生效的默认模型引用（{@code "platform"} 或 {@code "provider:{id}:{modelId}"}）。
     */
    private String defaultModelRef;

    /**
     * 平台默认模型条目。
     */
    private AvailableModelOptionVO platformDefault;

    /**
     * 用户已启用的自定义供应商分组列表。
     */
    @Builder.Default
    private List<AvailableModelGroupVO> customGroups = Collections.emptyList();
}
