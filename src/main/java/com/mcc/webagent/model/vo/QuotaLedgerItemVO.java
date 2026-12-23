package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;

/**
 * 配额变动流水单条明细视图对象。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class QuotaLedgerItemVO {

    private Long id;

    private Long userId;

    private String resourceCode;

    private String bizNo;

    private String freezeBizNo;

    private String actionType;

    private Long amount;

    private Long releasedFrozen;

    private Long availableAfter;

    private String remark;

    private OffsetDateTime createdAt;
}
