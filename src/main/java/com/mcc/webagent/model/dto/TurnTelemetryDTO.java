package com.mcc.webagent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 强类型单轮遥测与上下文快照持久化对象（映射 {@code chat_turn.telemetry jsonb}）：
 * 承载单轮耗时、TTFT/Decode 采样与最新上下文水位及 3 项构成，与 SQL 聚合标量列冷热分离。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class TurnTelemetryDTO {

    private long llmMs;

    private long toolMs;

    private long ttftMs;

    private int ttftSteps;

    private long decodeMs;

    private int decodeTokens;

    private Integer contextTokens;

    private Integer contextWindow;

    private ContextBreakdownDTO contextBreakdown;
}
