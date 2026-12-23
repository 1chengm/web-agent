package com.mcc.webagent.model.param;

import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.model.dto.TurnTelemetryDTO;
import lombok.Builder;
import lombok.Value;

/**
 * 轮次终态落盘参数对象（封装 {@code TurnPersistenceManager.finalizeTurnRecord} 全部终态字段，消除多参长列表）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Value
@Builder
public class TurnFinalizeParam {

    Long turnId;

    TurnStatusEnum finalStatus;

    String modelId;

    int promptTokens;

    int completionTokens;

    int cachedTokens;

    int cacheCreationTokens;

    int reasoningTokens;

    int stepCount;

    long elapsedMs;

    String errorCode;

    Integer afterContextSize;

    TurnTelemetryDTO telemetry;
}
