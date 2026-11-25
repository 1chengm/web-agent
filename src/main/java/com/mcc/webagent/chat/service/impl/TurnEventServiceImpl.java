package com.mcc.webagent.chat.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.chat.service.TurnEventService;
import com.mcc.webagent.common.constant.ChatConsts;
import com.mcc.webagent.common.constant.HttpHeaderConsts;
import com.mcc.webagent.common.constant.RedisKeyConsts;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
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
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@link TurnEventService} 默认实现：Redis Stream（{@code turn:{id}:events}，MAXLEN ~5000，TTL 1h）
 * 结合内存实时扇出与 15 秒心跳，确保断线重连零丢帧、零重复。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Service
public class TurnEventServiceImpl implements TurnEventService {

    private static final Logger logger = LoggerFactory.getLogger(TurnEventServiceImpl.class);
    private static final String FIELD_SEQ = "seq";
    private static final String FIELD_TYPE = "type";
    private static final String FIELD_PAYLOAD = "payload";

    private final WebAgentProperties.Turn turnProps;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper jackson2;
    private final ScheduledExecutorService heartbeatScheduler;

    private final Map<Long, AtomicInteger> seqCounters = new ConcurrentHashMap<>(32);
    private final Map<Long, CopyOnWriteArrayList<Subscriber>> subscribers = new ConcurrentHashMap<>(32);
    private final Map<Long, List<SerializedFrame>> inMemoryFallback = new ConcurrentHashMap<>(16);

    /**
     * 已序列化的单条 SSE 事件帧。
     */
    private record SerializedFrame(int seq, String type, String payloadJson) {
    }

    /**
     * 单个客户端 SSE 订阅会话（支持回放期间缓冲实时帧，切换阶段无竞态丢帧）。
     */
    private static final class Subscriber {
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

        synchronized boolean deliver(SerializedFrame frame) {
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
            synchronized (this) {
                if (closed.get()) {
                    return;
                }
                try {
                    emitter.send(SseEmitter.event().comment(HttpHeaderConsts.SSE_HEARTBEAT_COMMENT));
                } catch (IOException | IllegalStateException e) {
                    closeQuietly();
                }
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

    @Autowired
    public TurnEventServiceImpl(
            WebAgentProperties properties,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            @Qualifier("jackson2ObjectMapper") ObjectMapper jackson2,
            @Qualifier("sseHeartbeatScheduler") ScheduledExecutorService heartbeatScheduler) {
        this(properties.getTurn(), redisTemplateProvider.getIfAvailable(), jackson2, heartbeatScheduler);
    }

    public TurnEventServiceImpl(
            WebAgentProperties.Turn turnProps,
            StringRedisTemplate redisTemplate,
            ObjectMapper jackson2,
            ScheduledExecutorService heartbeatScheduler) {
        this.turnProps = turnProps;
        this.redisTemplate = redisTemplate;
        this.jackson2 = jackson2;
        this.heartbeatScheduler = heartbeatScheduler;
    }

    @Override
    public int publish(Long turnId, SseEventTypeEnum eventType, Map<String, Object> data) {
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

    @Override
    public void completeTurn(Long turnId) {
        CopyOnWriteArrayList<Subscriber> subs = subscribers.remove(turnId);
        if (subs != null) {
            for (Subscriber sub : subs) {
                synchronized (sub) {
                    if (sub.replaying.get()) {
                        sub.completeAfterReplay.set(true);
                    } else {
                        sub.closeCleanly();
                    }
                }
            }
        }
        seqCounters.remove(turnId);
    }

    @Override
    public SseEmitter subscribe(Long turnId, int afterSeq, boolean alreadyTerminal) {
        SseEmitter emitter = new SseEmitter(0L);
        Subscriber subscriber = new Subscriber(emitter, afterSeq);
        CopyOnWriteArrayList<Subscriber> list = subscribers.computeIfAbsent(
                turnId, k -> new CopyOnWriteArrayList<>());

        registerLifecycleCleanup(emitter, subscriber, turnId);
        if (!alreadyTerminal) {
            list.add(subscriber);
        }

        // 先补发历史帧，再排空回放期间缓冲的实时帧，避免断线重连丢帧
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
            long interval = Math.max(ChatConsts.MIN_HEARTBEAT_INTERVAL_SECONDS,
                    turnProps.getHeartbeatIntervalSeconds());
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
        synchronized (subscriber) {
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
        }
        if (subscriber.closed.get()) {
            list.remove(subscriber);
        }
    }

    private List<SerializedFrame> readFramesAfter(Long turnId, int afterSeq) {
        if (redisTemplate == null) {
            List<SerializedFrame> mem = inMemoryFallback.getOrDefault(turnId, Collections.emptyList());
            return mem.stream().filter(f -> f.seq() > afterSeq).toList();
        }
        String key = RedisKeyConsts.buildTurnStreamKey(turnId);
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
        if (redisTemplate == null) {
            inMemoryFallback.computeIfAbsent(turnId, k -> new CopyOnWriteArrayList<>()).add(frame);
            return;
        }
        String key = RedisKeyConsts.buildTurnStreamKey(turnId);
        Map<String, String> fields = new LinkedHashMap<>(4);
        fields.put(FIELD_SEQ, String.valueOf(frame.seq()));
        fields.put(FIELD_TYPE, frame.type());
        fields.put(FIELD_PAYLOAD, frame.payloadJson());

        long maxLen = turnProps.getStreamMaxLen() > 0 ? turnProps.getStreamMaxLen() : ChatConsts.DEFAULT_STREAM_MAX_LEN;
        long ttlSeconds = turnProps.getStreamTtlSeconds() > 0
                ? turnProps.getStreamTtlSeconds()
                : ChatConsts.DEFAULT_STREAM_TTL_SECONDS;

        redisTemplate.opsForStream().add(
                StreamRecords.string(fields).withStreamKey(key),
                RedisStreamCommands.XAddOptions.trim(
                        RedisStreamCommands.TrimOptions.maxLen(maxLen).approximate()));
        redisTemplate.expire(key, Duration.ofSeconds(ttlSeconds));
    }

    private String serializeData(Map<String, Object> data) {
        try {
            return jackson2.writeValueAsString(data != null ? data : Collections.emptyMap());
        } catch (Exception e) {
            logger.error("序列化 SSE 帧数据失败：{}", e.getMessage(), e);
            return "{}";
        }
    }
}
