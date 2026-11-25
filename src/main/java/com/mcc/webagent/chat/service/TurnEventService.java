package com.mcc.webagent.chat.service;

import com.mcc.webagent.agent.event.TurnEventPublisher;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 轮次热事件流服务接口：基于 Redis Stream 提供断线补帧与实时 SSE 订阅能力。
 *
 * @author mcc
 * @since 2026-11-24
 */
public interface TurnEventService extends TurnEventPublisher {

    /**
     * 订阅指定轮次的 SSE 事件流（先通过 {@code XRANGE} 补帧再无缝切换实时流）。
     *
     * @param turnId          轮次 ID
     * @param afterSeq        已消费的最大事件序号（仅推送大于该序号的帧）
     * @param alreadyTerminal 轮次是否已处于终态
     * @return SseEmitter 连接对象
     */
    SseEmitter subscribe(Long turnId, int afterSeq, boolean alreadyTerminal);

    /**
     * 标记轮次事件流结束，清理内存订阅并优雅关闭所有活跃连接。
     *
     * @param turnId 轮次 ID
     */
    void completeTurn(Long turnId);
}
