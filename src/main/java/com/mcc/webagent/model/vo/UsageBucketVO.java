package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 用户用量统计汇总桶视图对象（用于今日概览与周期总计）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class UsageBucketVO {

    private long totalTokens;

    private long uncachedInputTokens;

    private long cacheReadTokens;

    private long cacheWriteTokens;

    private long outputTokens;

    private long reasoningTokens;

    private long turnCount;

    private long stepCount;
}
