package com.mcc.webagent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 通用资源配额预冻结结果 DTO。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class QuotaFreezeResultDTO {

    /**
     * 是否命中免限额旁路（如 {@code quotaTier == 0} 无限等级）。
     */
    private boolean bypassed;

    /**
     * 本次实际冻结数额（可能触发残额兜底而小于预期冻结额）。
     */
    private long actualFrozen;

    /**
     * 本次冻结后剩余可用额度快照。
     */
    private long availableAfter;

    /**
     * 本次冻结对应的唯一幂等键。
     */
    private String bizNo;
}
