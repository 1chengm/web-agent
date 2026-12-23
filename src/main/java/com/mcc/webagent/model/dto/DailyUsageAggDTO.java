package com.mcc.webagent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * PostgreSQL 按日聚合查询返回的单日统计原始行对象（由 {@code ChatTurnMapper} 原生 {@code GROUP BY} 映射）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DailyUsageAggDTO {

    private String day;

    private long turnCount;

    private long stepCount;

    private long promptTokens;

    private long completionTokens;

    private long cachedTokens;

    private long cacheCreationTokens;

    private long reasoningTokens;
}
