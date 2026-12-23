package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * 配额流水分页视图对象。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class QuotaLedgerPageVO {

    @Builder.Default
    private List<QuotaLedgerItemVO> items = Collections.emptyList();

    private long total;

    private int page;

    private int size;
}
