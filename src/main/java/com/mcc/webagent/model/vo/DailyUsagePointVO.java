package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 用户单日用量序列数据点视图对象（按 {@code YYYY-MM-DD} 升序、空日零填充）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DailyUsagePointVO {

    private String date;

    private long totalTokens;

    private long uncachedInputTokens;

    private long cacheReadTokens;

    private long cacheWriteTokens;

    private long outputTokens;

    private long reasoningTokens;

    private long turnCount;

    private long stepCount;
}
