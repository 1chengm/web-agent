package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.event.SseFramePayloads;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.config.WebAgentProperties;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 轮次增量文本帧微批合并器（包级协作者）：
 * 将 40ms 窗口内同类型、同来源的连续 {@code text_delta}/{@code thinking_delta} 聚合为单帧再刷出，
 * 遇控制帧、订阅或轮次结束时立即刷出以保证严格有序。
 *
 * @author web-agent
 * @since 2026-12-06
 */
final class TurnDeltaCoalescer {

    @FunctionalInterface
    interface FrameEmitter {
        int emit(Long turnId, SseEventTypeEnum eventType, Map<String, Object> data);
    }

    private static final class Bucket {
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

    private final WebAgentProperties properties;
    private final ScheduledExecutorService scheduler;
    private final FrameEmitter emitter;
    private final Map<Long, Bucket> buckets = new ConcurrentHashMap<>(32);

    TurnDeltaCoalescer(
            WebAgentProperties properties,
            ScheduledExecutorService scheduler,
            FrameEmitter emitter) {
        this.properties = properties;
        this.scheduler = scheduler;
        this.emitter = emitter;
    }

    int publish(Long turnId, SseEventTypeEnum eventType, Map<String, Object> data, int currentSeq) {
        long windowMs = Math.max(0L, properties.getTurn().getDeltaCoalesceMs());
        Bucket bucket = buckets.computeIfAbsent(turnId, k -> new Bucket());
        bucket.lock.lock();
        try {
            if (windowMs > 0 && isCoalesceableDelta(eventType) && !bucket.closed && data != null) {
                String text = extractString(data, "text");
                if (text != null && !text.isEmpty()) {
                    String source = extractString(data, "source");
                    if (bucket.hasPending()
                            && (bucket.pendingType != eventType || !Objects.equals(bucket.pendingSource, source))) {
                        flushLocked(turnId, bucket, currentSeq);
                    }
                    if (!bucket.hasPending()) {
                        bucket.pendingType = eventType;
                        bucket.pendingSource = source;
                    }
                    bucket.pendingText.append(text);
                    if (bucket.pendingText.length() >= ChatConstant.MAX_DELTA_COALESCE_CHARS) {
                        return flushLocked(turnId, bucket, currentSeq);
                    }
                    if (bucket.flushTask == null && scheduler != null) {
                        long expectedGen = bucket.generation;
                        bucket.flushTask = scheduler.schedule(
                                () -> flushIfMatchingGeneration(turnId, bucket, expectedGen),
                                windowMs,
                                TimeUnit.MILLISECONDS);
                    }
                    return currentSeq;
                }
            }
            if (bucket.hasPending()) {
                flushLocked(turnId, bucket, currentSeq);
            }
            return emitter.emit(turnId, eventType, data);
        } finally {
            bucket.lock.unlock();
        }
    }

    void flushPending(Long turnId) {
        Bucket bucket = buckets.get(turnId);
        if (bucket == null) {
            return;
        }
        bucket.lock.lock();
        try {
            if (bucket.hasPending()) {
                flushLocked(turnId, bucket, 0);
            }
        } finally {
            bucket.lock.unlock();
        }
    }

    void closeAndFlush(Long turnId) {
        Bucket bucket = buckets.remove(turnId);
        if (bucket == null) {
            return;
        }
        bucket.lock.lock();
        try {
            bucket.closed = true;
            if (bucket.hasPending()) {
                flushLocked(turnId, bucket, 0);
            } else {
                bucket.cancelTimer();
            }
        } finally {
            bucket.lock.unlock();
        }
    }

    private void flushIfMatchingGeneration(Long turnId, Bucket bucket, long expectedGen) {
        bucket.lock.lock();
        try {
            if (bucket.generation != expectedGen) {
                return;
            }
            bucket.flushTask = null;
            if (bucket.hasPending()) {
                flushLocked(turnId, bucket, 0);
            }
        } finally {
            bucket.lock.unlock();
        }
    }

    private int flushLocked(Long turnId, Bucket bucket, int fallbackSeq) {
        bucket.cancelTimer();
        bucket.generation++;
        SseEventTypeEnum type = bucket.pendingType;
        String source = bucket.pendingSource;
        String text = bucket.pendingText.toString();
        bucket.pendingType = null;
        bucket.pendingSource = null;
        bucket.pendingText.setLength(0);
        if (type == null || text.isEmpty()) {
            return fallbackSeq;
        }
        return emitter.emit(turnId, type, new SseFramePayloads.TextFrame(source, text).toMap());
    }

    private static boolean isCoalesceableDelta(SseEventTypeEnum eventType) {
        return eventType == SseEventTypeEnum.TEXT_DELTA || eventType == SseEventTypeEnum.THINKING_DELTA;
    }

    private static String extractString(Map<String, Object> data, String key) {
        Object val = data.get(key);
        return val != null ? String.valueOf(val) : null;
    }
}
