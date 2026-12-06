package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.common.util.JsonUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.service.TurnEventService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;

/**
 * {@link TurnEventService} 默认门面实现：
 * 将 40ms 增量微批合并（{@link TurnDeltaCoalescer}）、Redis Stream 持久化回放（{@link TurnEventStreamStore}）
 * 与 SSE 订阅心跳扇出（{@link TurnSseBroadcaster}）解耦为三个单一职责协作者。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Slf4j
@Service
public class TurnEventServiceImpl implements TurnEventService {

    private final TurnEventStreamStore streamStore;
    private final TurnDeltaCoalescer deltaCoalescer;
    private final TurnSseBroadcaster sseBroadcaster;

    public TurnEventServiceImpl(
            WebAgentProperties properties,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            @Qualifier("sseHeartbeatScheduler") ScheduledExecutorService heartbeatScheduler) {
        this.streamStore = new TurnEventStreamStore(properties, redisTemplateProvider);
        this.sseBroadcaster = new TurnSseBroadcaster(properties, heartbeatScheduler);
        this.deltaCoalescer = new TurnDeltaCoalescer(properties, heartbeatScheduler, this::emitFrameNow);
    }

    @Override
    public int publish(Long turnId, SseEventTypeEnum eventType, Map<String, Object> data) {
        return deltaCoalescer.publish(turnId, eventType, data, streamStore.currentSeq(turnId));
    }

    @Override
    public void completeTurn(Long turnId) {
        deltaCoalescer.closeAndFlush(turnId);
        sseBroadcaster.completeTurn(turnId);
        streamStore.clearCounter(turnId);
    }

    @Override
    public SseEmitter subscribe(Long turnId, int afterSeq, boolean alreadyTerminal) {
        deltaCoalescer.flushPending(turnId);
        List<TurnEventFrame> replayFrames = streamStore.readAfter(turnId, afterSeq);
        return sseBroadcaster.subscribe(turnId, afterSeq, alreadyTerminal, replayFrames);
    }

    private int emitFrameNow(Long turnId, SseEventTypeEnum eventType, Map<String, Object> data) {
        int seq = streamStore.nextSeq(turnId);
        String payloadJson = JsonUtils.toJsonOrFallback(data != null ? data : Collections.emptyMap(), "{}");
        TurnEventFrame frame = new TurnEventFrame(seq, eventType.getCode(), payloadJson);
        streamStore.append(turnId, frame);
        sseBroadcaster.broadcast(turnId, frame);
        return seq;
    }
}
