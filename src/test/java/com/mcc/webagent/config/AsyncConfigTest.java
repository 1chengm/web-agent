package com.mcc.webagent.config;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link AsyncConfig} 虚拟线程执行器单元测试：验证命名虚拟线程运行特性与有界并发背压拒绝机制。
 *
 * @author web-agent
 * @since 2026-12-06
 */
class AsyncConfigTest {

    @Test
    void turnAndChannelExecutorsRunOnNamedVirtualThreads() throws Exception {
        AsyncConfig config = new AsyncConfig();
        ExecutorService turnExecutor = config.turnExecutor();
        ExecutorService channelExecutor = config.channelExecutor();
        try {
            AtomicBoolean turnVirtual = new AtomicBoolean(false);
            AtomicReference<String> turnName = new AtomicReference<>();
            turnExecutor.submit(() -> {
                turnVirtual.set(Thread.currentThread().isVirtual());
                turnName.set(Thread.currentThread().getName());
            }).get(5, TimeUnit.SECONDS);

            AtomicBoolean channelVirtual = new AtomicBoolean(false);
            AtomicReference<String> channelName = new AtomicReference<>();
            channelExecutor.submit(() -> {
                channelVirtual.set(Thread.currentThread().isVirtual());
                channelName.set(Thread.currentThread().getName());
            }).get(5, TimeUnit.SECONDS);

            assertThat(turnVirtual.get()).isTrue();
            assertThat(turnName.get()).startsWith("turn-worker-");
            assertThat(channelVirtual.get()).isTrue();
            assertThat(channelName.get()).startsWith("channel-ingress-");
        } finally {
            turnExecutor.shutdownNow();
            channelExecutor.shutdownNow();
        }
    }

    @Test
    void boundedVirtualExecutorRejectsWhenConcurrencyLimitReachedAndRecoversAfterRelease() throws Exception {
        ExecutorService bounded = AsyncConfig.createBoundedVirtualExecutor("test-vt-", 1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> first = bounded.submit(() -> {
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            });
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

            assertThatThrownBy(() -> bounded.execute(() -> { }))
                    .isInstanceOf(RejectedExecutionException.class);

            release.countDown();
            first.get(5, TimeUnit.SECONDS);

            AtomicBoolean secondRan = new AtomicBoolean(false);
            bounded.submit(() -> secondRan.set(true)).get(5, TimeUnit.SECONDS);
            assertThat(secondRan.get()).isTrue();
        } finally {
            release.countDown();
            bounded.shutdownNow();
        }
    }
}
