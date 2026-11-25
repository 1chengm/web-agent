package com.mcc.webagent.agent.event;

import com.mcc.webagent.common.enums.SseEventTypeEnum;

import java.util.Map;

/**
 * 对外标准 9 类 SSE 事件帧数据结构。
 *
 * @param seq  严格单调递增的正整数事件序号
 * @param type SSE 事件类型枚举
 * @param data JSON 序列化载荷映射表
 * @author web-agent
 * @since 2026-11-24
 */
public record SseFrame(int seq, SseEventTypeEnum type, Map<String, Object> data) {
}
