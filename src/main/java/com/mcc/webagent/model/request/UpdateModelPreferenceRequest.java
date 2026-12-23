package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 更新当前用户默认模型偏好请求入参。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
public class UpdateModelPreferenceRequest {

    /**
     * 模型引用：{@code "platform"}（或空串表示平台默认）或 {@code "provider:{id}:{modelId}"}。
     */
    private String modelRef;
}
