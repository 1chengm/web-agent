package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 整会话聚合遥测视图对象（挂载于 {@link ConversationDetailVO#getTelemetry()}，1:1 支撑底栏三胶囊与三弹层）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SessionTelemetryVO {

    private int turns;

    private int steps;

    private long llmMs;

    private long toolMs;

    private long ttftMs;

    private int ttftSteps;

    private long decodeMs;

    private long decodeTokens;

    private long totalTokens;

    private long uncachedInputTokens;

    private long cacheReadTokens;

    private long cacheWriteTokens;

    private long outputTokens;

    private long reasoningTokens;

    private ContextUsageVO context;
}
