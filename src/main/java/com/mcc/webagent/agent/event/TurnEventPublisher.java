package com.mcc.webagent.agent.event;

import com.mcc.webagent.common.enums.SseEventTypeEnum;

import java.util.Map;

/**
 * 轮次事件发布函数式接口，将智能体事件映射器与底层 Redis Stream / SSE 传输层解耦。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@FunctionalInterface
public interface TurnEventPublisher {

    /**
     * 发布一条标准 SSE 事件帧并返回分配的单调递增序号。
     *
     * @param turnId    轮次主键 ID
     * @param eventType 标准 SSE 事件类型枚举
     * @param data      可序列化为 JSON 的载荷数据
     * @return 分配的事件序号
     */
    int publish(Long turnId, SseEventTypeEnum eventType, Map<String, Object> data);
}
