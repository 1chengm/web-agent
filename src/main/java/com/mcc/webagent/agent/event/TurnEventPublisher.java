package com.mcc.webagent.agent.event;

import com.mcc.webagent.common.enums.SseEventTypeEnum;

/**
 * 轮次事件发布函数式接口，用于向 Redis Stream 与 SSE 连接推送标准帧。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@FunctionalInterface
public interface TurnEventPublisher {

    /**
     * 发布一条标准 SSE 事件帧并返回单调递增序号。
     */
    int publish(Long turnId, SseEventTypeEnum eventType, Object data);
}
