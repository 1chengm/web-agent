package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.constant.HttpHeaderConstant;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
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
import java.util.concurrent.locks.ReentrantLock;

/**
 * 轮次 SSE 订阅者连接、回放平滑切换与心跳广播器（包级协作者）。
 *
 * @author web-agent
 * @since 2026-12-06
 */
final class TurnSseBroadcaster {

    private static final class Subscriber {
        final ReentrantLock lock = new ReentrantLock();
        final SseEmitter emitter;
        final Queue<TurnEventFrame> pendingDuringReplay = new ConcurrentLinkedQueue<>();
        final AtomicBoolean replaying = new AtomicBoolean(true);
        final AtomicBoolean completeAfterReplay = new AtomicBoolean(false);
        final AtomicBoolean closed = new AtomicBoolean(false);
        volatile int lastSentSeq;
        volatile ScheduledFuture<?> heartbeatFuture;

        Subscriber(SseEmitter emitter, int afterSeq) {
            this.emitter = emitter;
            this.lastSentSeq = afterSeq;
        }

        boolean deliver(TurnEventFrame frame) {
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

        void onLiveFrame(TurnEventFrame frame) {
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

    private final WebAgentProperties properties;
    private final ScheduledExecutorService heartbeatScheduler;
    private final Map<Long, CopyOnWriteArrayList<Subscriber>> subscribers = new ConcurrentHashMap<>(32);

    TurnSseBroadcaster(WebAgentProperties properties, ScheduledExecutorService heartbeatScheduler) {
        this.properties = properties;
        this.heartbeatScheduler = heartbeatScheduler;
    }

    void broadcast(Long turnId, TurnEventFrame frame) {
        CopyOnWriteArrayList<Subscriber> subs = subscribers.get(turnId);
        if (subs == null) {
            return;
        }
        for (Subscriber sub : subs) {
            sub.onLiveFrame(frame);
            if (sub.closed.get()) {
                subs.remove(sub);
            }
        }
    }

    SseEmitter subscribe(Long turnId, int afterSeq, boolean alreadyTerminal, List<TurnEventFrame> replayFrames) {
        SseEmitter emitter = new SseEmitter(0L);
        Subscriber subscriber = new Subscriber(emitter, afterSeq);
        CopyOnWriteArrayList<Subscriber> list = subscribers.computeIfAbsent(turnId, k -> new CopyOnWriteArrayList<>());

        registerLifecycleCleanup(emitter, subscriber, turnId);
        if (!alreadyTerminal) {
            list.add(subscriber);
        }

        for (TurnEventFrame frame : replayFrames) {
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
        if (!subscriber.closed.get() && heartbeatScheduler != null) {
            long interval = Math.max(ChatConstant.MIN_HEARTBEAT_INTERVAL_SECONDS,
                    properties.getTurn().getHeartbeatIntervalSeconds());
            subscriber.heartbeatFuture = heartbeatScheduler.scheduleAtFixedRate(
                    subscriber::sendHeartbeat, interval, interval, TimeUnit.SECONDS);
        }
        return emitter;
    }

    void completeTurn(Long turnId) {
        CopyOnWriteArrayList<Subscriber> subs = subscribers.remove(turnId);
        if (subs == null) {
            return;
        }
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
            TurnEventFrame buffered;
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
}
