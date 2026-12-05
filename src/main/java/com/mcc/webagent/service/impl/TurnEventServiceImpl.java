package com.mcc.webagent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.event.SseFramePayloads;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.constant.HttpHeaderConstant;
import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.service.TurnEventService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * {@link TurnEventService} 默认实现：Redis Stream（{@code turn:events:{id}}，MAXLEN ~20000，TTL 1h）
 * 结合内存实时扇出与 15 秒心跳，确保断线重连零丢帧、零重复。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TurnEventServiceImpl implements TurnEventService {

    private static final String FIELD_SEQ = "seq";
    private static final String FIELD_TYPE = "type";
    private static final String FIELD_PAYLOAD = "payload";

    private final WebAgentProperties properties;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    @Qualifier("jackson2ObjectMapper")
    private final ObjectMapper jackson2;
    @Qualifier("sseHeartbeatScheduler")
    private final ScheduledExecutorService heartbeatScheduler;

    private final Map<Long, AtomicInteger> seqCounters = new ConcurrentHashMap<>(32);
    private final Map<Long, DeltaCoalescer> coalescers = new ConcurrentHashMap<>(32);
    private final Map<Long, CopyOnWriteArrayList<Subscriber>> subscribers = new ConcurrentHashMap<>(32);
    private final Map<Long, List<SerializedFrame>> inMemoryFallback = new ConcurrentHashMap<>(16);

    private record SerializedFrame(int seq, String type, String payloadJson) {
    }

    /**
     * 单轮次增量帧微批合并器：将 40ms 窗口内同类型、同来源的连续 {@code text_delta}/{@code thinking_delta}
     * 聚合为单条 Redis Stream 记录与 SSE 帧，降低高频 Token 写入放大；遇控制帧、订阅或轮次结束立即刷出。
     */
    private static final class DeltaCoalescer {
        final ReentrantLock lock = new ReentrantLock();
        SseEventTypeEnum pendingType;
        String pendingSource;
        final StringBuilder pendingText = new StringBuilder(256);
        ScheduledFuture<?> flushTask;
        long generation;
        boolean closed;

        boolean hasPending() {
            return pendingType != null && !pendingText.isEmpty();
        }

        void cancelTimer() {
            if (flushTask != null) {
                flushTask.cancel(false);
                flushTask = null;
            }
        }
    }

    private static final class Subscriber {
        final ReentrantLock lock = new ReentrantLock();
        final SseEmitter emitter;
        final Queue<SerializedFrame> pendingDuringReplay = new ConcurrentLinkedQueue<>();
        final AtomicBoolean replaying = new AtomicBoolean(true);
        final AtomicBoolean completeAfterReplay = new AtomicBoolean(false);
        final AtomicBoolean closed = new AtomicBoolean(false);
        volatile int lastSentSeq;
        volatile ScheduledFuture<?> heartbeatFuture;

        Subscriber(SseEmitter emitter, int afterSeq) {
            this.emitter = emitter;
            this.lastSentSeq = afterSeq;
        }

        boolean deliver(SerializedFrame frame) {
            lock.lock();
            try {
                if (closed.get()) {
                    return false;
                }
                if (frame.seq() <= lastSentSeq) {
                    return true;
                }
                try {
                    emitter.send(SseEmitter.event()
                            .id(String.valueOf(frame.seq()))
                            .name(frame.type())
                            .data(frame.payloadJson(), MediaType.TEXT_PLAIN));
                    lastSentSeq = frame.seq();
                    if (SseEventTypeEnum.TURN_END.matches(frame.type())) {
                        closeCleanly();
                    }
                    return true;
                } catch (IOException | IllegalStateException e) {
                    closeQuietly();
                    return false;
                }
            } finally {
                lock.unlock();
            }
        }

        void onLiveFrame(SerializedFrame frame) {
            if (closed.get()) {
                return;
            }
            if (replaying.get()) {
                pendingDuringReplay.add(frame);
                return;
            }
            deliver(frame);
        }

        void sendHeartbeat() {
            if (closed.get()) {
                return;
            }
            lock.lock();
            try {
                if (closed.get()) {
                    return;
                }
                try {
                    emitter.send(SseEmitter.event().comment(HttpHeaderConstant.SSE_HEARTBEAT_COMMENT));
                } catch (IOException | IllegalStateException e) {
                    closeQuietly();
                }
            } finally {
                lock.unlock();
            }
        }

        void closeCleanly() {
            if (closed.compareAndSet(false, true)) {
                cancelHeartbeat();
                try {
                    emitter.complete();
                } catch (Exception ignored) {
                    // 连接已断开时忽略关闭异常
                }
            }
        }

        void closeQuietly() {
            if (closed.compareAndSet(false, true)) {
                cancelHeartbeat();
            }
        }

        private void cancelHeartbeat() {
            ScheduledFuture<?> f = heartbeatFuture;
            if (f != null) {
                f.cancel(false);
            }
        }
    }

    @Override
    public int publish(Long turnId, SseEventTypeEnum eventType, Map<String, Object> data) {
        long windowMs = resolveCoalesceWindowMs();
        DeltaCoalescer coalescer = coalescers.computeIfAbsent(turnId, k -> new DeltaCoalescer());
        coalescer.lock.lock();
        try {
            if (windowMs > 0 && isCoalesceableDelta(eventType) && !coalescer.closed && data != null) {
                String text = extractString(data, "text");
                if (text != null && !text.isEmpty()) {
                    String source = extractString(data, "source");
                    if (coalescer.hasPending()
                            && (coalescer.pendingType != eventType || !Objects.equals(coalescer.pendingSource, source))) {
                        flushLocked(turnId, coalescer);
                    }
                    if (!coalescer.hasPending()) {
                        coalescer.pendingType = eventType;
                        coalescer.pendingSource = source;
                    }
                    coalescer.pendingText.append(text);
                    if (coalescer.pendingText.length() >= ChatConstant.MAX_DELTA_COALESCE_CHARS) {
                        return flushLocked(turnId, coalescer);
                    }
                    if (coalescer.flushTask == null && heartbeatScheduler != null) {
                        long expectedGen = coalescer.generation;
                        coalescer.flushTask = heartbeatScheduler.schedule(
                                () -> flushIfPending(turnId, coalescer, expectedGen),
                                windowMs,
                                TimeUnit.MILLISECONDS);
                    }
                    return currentSeq(turnId);
                }
            }
            if (coalescer.hasPending()) {
                flushLocked(turnId, coalescer);
            }
            return emitFrameNow(turnId, eventType, data);
        } finally {
            coalescer.lock.unlock();
        }
    }

    @Override
    public void completeTurn(Long turnId) {
        DeltaCoalescer coalescer = coalescers.remove(turnId);
        if (coalescer != null) {
            coalescer.lock.lock();
            try {
                coalescer.closed = true;
                if (coalescer.hasPending()) {
                    flushLocked(turnId, coalescer);
                } else {
                    coalescer.cancelTimer();
                }
            } finally {
                coalescer.lock.unlock();
            }
        }
        CopyOnWriteArrayList<Subscriber> subs = subscribers.remove(turnId);
        if (subs != null) {
            for (Subscriber sub : subs) {
                sub.lock.lock();
                try {
                    if (sub.replaying.get()) {
                        sub.completeAfterReplay.set(true);
                    } else {
                        sub.closeCleanly();
                    }
                } finally {
                    sub.lock.unlock();
                }
            }
        }
        seqCounters.remove(turnId);
    }

    @Override
    public SseEmitter subscribe(Long turnId, int afterSeq, boolean alreadyTerminal) {
        flushPendingDelta(turnId);
        SseEmitter emitter = new SseEmitter(0L);
        Subscriber subscriber = new Subscriber(emitter, afterSeq);
        CopyOnWriteArrayList<Subscriber> list = subscribers.computeIfAbsent(
                turnId, k -> new CopyOnWriteArrayList<>());

        registerLifecycleCleanup(emitter, subscriber, turnId);
        if (!alreadyTerminal) {
            list.add(subscriber);
        }

        for (SerializedFrame frame : readFramesAfter(turnId, afterSeq)) {
            if (!subscriber.deliver(frame)) {
                list.remove(subscriber);
                return emitter;
            }
        }
        if (subscriber.closed.get()) {
            list.remove(subscriber);
            return emitter;
        }
        if (alreadyTerminal) {
            subscriber.closeCleanly();
            return emitter;
        }

        drainReplayBufferAndSwitchLive(subscriber, list);
        if (!subscriber.closed.get()) {
            long interval = Math.max(ChatConstant.MIN_HEARTBEAT_INTERVAL_SECONDS,
                    properties.getTurn().getHeartbeatIntervalSeconds());
            subscriber.heartbeatFuture = heartbeatScheduler.scheduleAtFixedRate(
                    subscriber::sendHeartbeat, interval, interval, TimeUnit.SECONDS);
        }
        return emitter;
    }

    private void registerLifecycleCleanup(SseEmitter emitter, Subscriber subscriber, Long turnId) {
        Runnable cleanup = () -> {
            subscriber.closeQuietly();
            CopyOnWriteArrayList<Subscriber> current = subscribers.get(turnId);
            if (current != null) {
                current.remove(subscriber);
            }
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());
    }

    private void drainReplayBufferAndSwitchLive(Subscriber subscriber, CopyOnWriteArrayList<Subscriber> list) {
        subscriber.lock.lock();
        try {
            SerializedFrame buffered;
            while ((buffered = subscriber.pendingDuringReplay.poll()) != null) {
                if (!subscriber.deliver(buffered)) {
                    list.remove(subscriber);
                    return;
                }
            }
            subscriber.replaying.set(false);
            if (subscriber.completeAfterReplay.get() && !subscriber.closed.get()) {
                subscriber.closeCleanly();
            }
        } finally {
            subscriber.lock.unlock();
        }
        if (subscriber.closed.get()) {
            list.remove(subscriber);
        }
    }

    private List<SerializedFrame> readFramesAfter(Long turnId, int afterSeq) {
        StringRedisTemplate redisTemplate = resolveRedisTemplate();
        if (redisTemplate == null) {
            List<SerializedFrame> mem = inMemoryFallback.getOrDefault(turnId, Collections.emptyList());
            return mem.stream().filter(f -> f.seq() > afterSeq).toList();
        }
        String key = RedisKeyConstant.buildTurnStreamKey(turnId);
        List<MapRecord<String, Object, Object>> records =
                redisTemplate.opsForStream().range(key, Range.unbounded());
        if (records == null || records.isEmpty()) {
            return Collections.emptyList();
        }
        List<SerializedFrame> out = new ArrayList<>(records.size());
        for (MapRecord<String, Object, Object> rec : records) {
            Map<Object, Object> map = rec.getValue();
            Object seqObj = map.get(FIELD_SEQ);
            Object typeObj = map.get(FIELD_TYPE);
            Object payloadObj = map.get(FIELD_PAYLOAD);
            if (seqObj == null || typeObj == null) {
                continue;
            }
            try {
                int seq = Integer.parseInt(String.valueOf(seqObj));
                if (seq > afterSeq) {
                    out.add(new SerializedFrame(
                            seq,
                            String.valueOf(typeObj),
                            payloadObj != null ? String.valueOf(payloadObj) : "{}"));
                }
            } catch (NumberFormatException ignored) {
                // 忽略异常格式的流条目
            }
        }
        return out;
    }

    private void persistToStream(Long turnId, SerializedFrame frame) {
        StringRedisTemplate redisTemplate = resolveRedisTemplate();
        if (redisTemplate == null) {
            inMemoryFallback.computeIfAbsent(turnId, k -> new CopyOnWriteArrayList<>()).add(frame);
            return;
        }
        String key = RedisKeyConstant.buildTurnStreamKey(turnId);
        Map<String, String> fields = new LinkedHashMap<>(4);
        fields.put(FIELD_SEQ, String.valueOf(frame.seq()));
        fields.put(FIELD_TYPE, frame.type());
        fields.put(FIELD_PAYLOAD, frame.payloadJson());

        WebAgentProperties.Turn turnProps = properties.getTurn();
        long maxLen = turnProps.getStreamMaxLen() > 0 ? turnProps.getStreamMaxLen() : ChatConstant.DEFAULT_STREAM_MAX_LEN;
        long ttlSeconds = turnProps.getStreamTtlSeconds() > 0
                ? turnProps.getStreamTtlSeconds()
                : ChatConstant.DEFAULT_STREAM_TTL_SECONDS;

        redisTemplate.opsForStream().add(
                StreamRecords.string(fields).withStreamKey(key),
                RedisStreamCommands.XAddOptions.trim(
                        RedisStreamCommands.TrimOptions.maxLen(maxLen).approximate()));
        redisTemplate.expire(key, Duration.ofSeconds(ttlSeconds));
    }

    private int emitFrameNow(Long turnId, SseEventTypeEnum eventType, Map<String, Object> data) {
        int seq = seqCounters.computeIfAbsent(turnId, id -> new AtomicInteger(0)).incrementAndGet();
        String payloadJson = serializeData(data);
        SerializedFrame frame = new SerializedFrame(seq, eventType.getCode(), payloadJson);

        persistToStream(turnId, frame);

        CopyOnWriteArrayList<Subscriber> subs = subscribers.get(turnId);
        if (subs != null) {
            for (Subscriber sub : subs) {
                sub.onLiveFrame(frame);
                if (sub.closed.get()) {
                    subs.remove(sub);
                }
            }
        }
        return seq;
    }

    private void flushPendingDelta(Long turnId) {
        DeltaCoalescer coalescer = coalescers.get(turnId);
        if (coalescer != null) {
            coalescer.lock.lock();
            try {
                if (coalescer.hasPending()) {
                    flushLocked(turnId, coalescer);
                }
            } finally {
                coalescer.lock.unlock();
            }
        }
    }

    private void flushIfPending(Long turnId, DeltaCoalescer coalescer, long expectedGen) {
        coalescer.lock.lock();
        try {
            if (coalescer.generation != expectedGen) {
                return;
            }
            coalescer.flushTask = null;
            if (coalescer.hasPending()) {
                flushLocked(turnId, coalescer);
            }
        } finally {
            coalescer.lock.unlock();
        }
    }

    private int flushLocked(Long turnId, DeltaCoalescer coalescer) {
        coalescer.cancelTimer();
        coalescer.generation++;
        SseEventTypeEnum type = coalescer.pendingType;
        String source = coalescer.pendingSource;
        String text = coalescer.pendingText.toString();
        coalescer.pendingType = null;
        coalescer.pendingSource = null;
        coalescer.pendingText.setLength(0);
        if (type == null || text.isEmpty()) {
            return currentSeq(turnId);
        }
        return emitFrameNow(turnId, type, new SseFramePayloads.TextFrame(source, text).toMap());
    }

    private int currentSeq(Long turnId) {
        AtomicInteger counter = seqCounters.get(turnId);
        return counter != null ? counter.get() : 0;
    }

    private long resolveCoalesceWindowMs() {
        return Math.max(0L, properties.getTurn().getDeltaCoalesceMs());
    }

    private static boolean isCoalesceableDelta(SseEventTypeEnum eventType) {
        return eventType == SseEventTypeEnum.TEXT_DELTA || eventType == SseEventTypeEnum.THINKING_DELTA;
    }

    private static String extractString(Map<String, Object> data, String key) {
        Object val = data.get(key);
        return val != null ? String.valueOf(val) : null;
    }

    private StringRedisTemplate resolveRedisTemplate() {
        return redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null;
    }

    private String serializeData(Map<String, Object> data) {
        try {
            return jackson2.writeValueAsString(data != null ? data : Collections.emptyMap());
        } catch (Exception e) {
            log.error("序列化 SSE 帧数据失败：{}", e.getMessage(), e);
            return "{}";
        }
    }
}
