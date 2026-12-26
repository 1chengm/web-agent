package com.mcc.webagent.service.impl;

import com.mcc.webagent.cache.CacheService;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.constant.HttpHeaderConstant;
import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.common.util.JsonUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.service.TurnEventService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@link TurnEventService} 默认实现：负责轮次事件写入 Redis Stream、实时 SSE 推送、断线补帧与心跳保活。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Service
@RequiredArgsConstructor
public class TurnEventServiceImpl implements TurnEventService {

    private static final String FIELD_SEQ = "seq";
    private static final String FIELD_TYPE = "type";
    private static final String FIELD_PAYLOAD = "payload";

    private final WebAgentProperties properties;
    private final CacheService cacheService;
    @Qualifier("sseHeartbeatScheduler")
    private final ScheduledExecutorService heartbeatScheduler;

    private final Map<Long, AtomicInteger> seqCounters = new ConcurrentHashMap<>(32);
    private final Map<Long, CopyOnWriteArrayList<SseSubscriber>> subscribers = new ConcurrentHashMap<>(32);

    @Override
    public int publish(Long turnId, SseEventTypeEnum eventType, Object data) {
        int seq = seqCounters.computeIfAbsent(turnId, id -> new AtomicInteger(0)).incrementAndGet();
        String type = eventType.getCode();
        String payload = JsonUtils.toJsonOrFallback(data != null ? data : Collections.emptyMap(), "{}");

        appendToStream(turnId, seq, type, payload);

        CopyOnWriteArrayList<SseSubscriber> list = subscribers.get(turnId);
        if (list != null) {
            for (SseSubscriber sub : list) {
                if (!sub.send(seq, type, payload)) {
                    list.remove(sub);
                }
            }
        }
        return seq;
    }

    @Override
    public SseEmitter subscribe(Long turnId, int afterSeq, boolean alreadyTerminal) {
        SseEmitter emitter = new SseEmitter(0L);
        SseSubscriber sub = new SseSubscriber(emitter, afterSeq);
        CopyOnWriteArrayList<SseSubscriber> list = subscribers.computeIfAbsent(turnId, k -> new CopyOnWriteArrayList<>());

        Runnable cleanup = () -> {
            sub.closeQuietly();
            list.remove(sub);
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());

        synchronized (sub) {
            if (!alreadyTerminal) {
                list.add(sub);
            }
            for (Map<String, String> record : readStreamAfter(turnId, afterSeq)) {
                int seq = parseSeq(record.get(FIELD_SEQ));
                String type = record.get(FIELD_TYPE);
                String payload = record.getOrDefault(FIELD_PAYLOAD, "{}");
                if (seq > afterSeq && type != null && !sub.send(seq, type, payload)) {
                    list.remove(sub);
                    return emitter;
                }
            }
            if (alreadyTerminal) {
                sub.complete();
                return emitter;
            }
        }

        if (!sub.closed && heartbeatScheduler != null) {
            long interval = Math.max(
                    ChatConstant.MIN_HEARTBEAT_INTERVAL_SECONDS,
                    properties.getTurn().getHeartbeatIntervalSeconds());
            sub.heartbeat = heartbeatScheduler.scheduleAtFixedRate(
                    sub::sendHeartbeat, interval, interval, TimeUnit.SECONDS);
        }
        return emitter;
    }

    @Override
    public void completeTurn(Long turnId) {
        seqCounters.remove(turnId);
        CopyOnWriteArrayList<SseSubscriber> list = subscribers.remove(turnId);
        if (list != null) {
            for (SseSubscriber sub : list) {
                sub.complete();
            }
        }
    }

    private void appendToStream(Long turnId, int seq, String type, String payload) {
        Map<String, String> fields = new LinkedHashMap<>(4);
        fields.put(FIELD_SEQ, String.valueOf(seq));
        fields.put(FIELD_TYPE, type);
        fields.put(FIELD_PAYLOAD, payload);

        WebAgentProperties.Turn turnProps = properties.getTurn();
        long maxLen = turnProps.getStreamMaxLen() > 0 ? turnProps.getStreamMaxLen() : ChatConstant.DEFAULT_STREAM_MAX_LEN;
        long ttlSeconds = turnProps.getStreamTtlSeconds() > 0
                ? turnProps.getStreamTtlSeconds()
                : ChatConstant.DEFAULT_STREAM_TTL_SECONDS;
        cacheService.streamAdd(RedisKeyConstant.buildTurnStreamKey(turnId), fields, maxLen, Duration.ofSeconds(ttlSeconds));
    }

    private List<Map<String, String>> readStreamAfter(Long turnId, int afterSeq) {
        List<Map<String, String>> records = cacheService.streamRange(RedisKeyConstant.buildTurnStreamKey(turnId));
        return records != null ? records : Collections.emptyList();
    }

    private static int parseSeq(String raw) {
        if (raw == null) {
            return -1;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static final class SseSubscriber {
        private final SseEmitter emitter;
        private int lastSentSeq;
        private volatile boolean closed;
        private volatile ScheduledFuture<?> heartbeat;

        SseSubscriber(SseEmitter emitter, int afterSeq) {
            this.emitter = emitter;
            this.lastSentSeq = afterSeq;
        }

        synchronized boolean send(int seq, String type, String payload) {
            if (closed) {
                return false;
            }
            if (seq <= lastSentSeq) {
                return true;
            }
            try {
                emitter.send(SseEmitter.event()
                        .id(String.valueOf(seq))
                        .name(type)
                        .data(payload, MediaType.TEXT_PLAIN));
                lastSentSeq = seq;
                if (SseEventTypeEnum.TURN_END.matches(type)) {
                    complete();
                }
                return true;
            } catch (IOException | IllegalStateException e) {
                closeQuietly();
                return false;
            }
        }

        synchronized void sendHeartbeat() {
            if (closed) {
                return;
            }
            try {
                emitter.send(SseEmitter.event().comment(HttpHeaderConstant.SSE_HEARTBEAT_COMMENT));
            } catch (IOException | IllegalStateException e) {
                closeQuietly();
            }
        }

        synchronized void complete() {
            if (closed) {
                return;
            }
            closed = true;
            cancelHeartbeat();
            try {
                emitter.complete();
            } catch (Exception ignored) {
                // Ignore already-closed emitter
            }
        }

        void closeQuietly() {
            closed = true;
            cancelHeartbeat();
        }

        private void cancelHeartbeat() {
            ScheduledFuture<?> f = heartbeat;
            if (f != null) {
                f.cancel(false);
            }
        }
    }
}
