package com.mcc.webagent.model.vo;

import com.mcc.webagent.model.dto.ProviderModelItemDTO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;

/**
 * 自定义模型供应商视图对象（仅返回脱敏后的 {@code apiKeyMasked}，绝不回传明文或密文）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ModelProviderVO {

    private Long id;

    private String providerCode;

    private String displayName;

    private String protocol;

    private String baseUrl;

    private String apiKeyMasked;

    @Builder.Default
    private List<ProviderModelItemDTO> models = Collections.emptyList();

    private Boolean enabled;

    private OffsetDateTime createdAt;

    private OffsetDateTime updatedAt;
}
