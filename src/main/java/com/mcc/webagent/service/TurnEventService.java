package com.mcc.webagent.service;

import com.mcc.webagent.agent.event.TurnEventPublisher;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 轮次热事件流服务接口：基于 Redis Stream 提供断线补帧与实时 SSE 订阅能力。
 *
 * @author mcc
 * @since 2026-11-24
 */
public interface TurnEventService extends TurnEventPublisher {

    SseEmitter subscribe(Long turnId, int afterSeq, boolean alreadyTerminal);

    void completeTurn(Long turnId);
}
