package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 单轮助手消息用量视图对象（挂载于 {@link MessageVO#getUsage()}，支持刷新后单轮明细回显）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class TurnUsageVO {

    private int promptTokens;

    private int completionTokens;

    private int cachedTokens;

    private int cacheCreationTokens;

    private int reasoningTokens;

    private long elapsedMs;

    private int stepCount;

    private long llmMs;

    private long toolMs;
}
