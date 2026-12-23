package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * 按自定义供应商归类的可用模型分组视图对象。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AvailableModelGroupVO {

    private Long providerId;

    private String providerCode;

    private String displayName;

    private String protocol;

    @Builder.Default
    private List<AvailableModelOptionVO> models = Collections.emptyList();
}
