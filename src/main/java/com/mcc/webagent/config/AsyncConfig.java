package com.mcc.webagent.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Java 21 虚拟线程执行器与轻量定时调度配置类。
 * <ul>
 *   <li>I/O 密集型异步执行器（{@code turnExecutor}、{@code channelExecutor}）使用命名虚拟线程
 *       + {@link Semaphore} 有界并发护栏，既享受轻量线程高吞吐，又保留防打爆下游/连接池的背压拒绝能力；</li>
 *   <li>心跳与重连定时调度器（{@code sseHeartbeatScheduler}、{@code channelHeartbeatScheduler}）保留极小核心数平台调度线程。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Configuration
public class AsyncConfig {

    /**
     * 对话轮次虚拟线程执行器最大并发许可数（背压护栏）。
     */
    private static final int TURN_MAX_CONCURRENCY = 256;

    /**
     * SSE 心跳调度线程池核心线程数。
     */
    private static final int HEARTBEAT_CORE_POOL_SIZE = 2;

    /**
     * IM 渠道入站分发虚拟线程执行器最大并发许可数（背压护栏）。
     */
    private static final int CHANNEL_MAX_CONCURRENCY = 128;

    /**
     * IM 渠道长连接心跳与重连调度线程池核心线程数。
     */
    private static final int CHANNEL_HEARTBEAT_CORE_POOL_SIZE = 2;

    /**
     * 注册对话轮次异步执行器（Java 21 命名虚拟线程 + 有界并发护栏）。
     *
     * @return 有界虚拟线程执行器实例
     */
    @Bean(name = "turnExecutor", destroyMethod = "shutdown")
    public ExecutorService turnExecutor() {
        return createBoundedVirtualExecutor("turn-worker-", TURN_MAX_CONCURRENCY);
    }

    /**
     * 注册 SSE 心跳保活定时调度线程池。
     *
     * @return 定时调度线程池实例
     */
    @Bean(name = "sseHeartbeatScheduler", destroyMethod = "shutdownNow")
    public ScheduledExecutorService sseHeartbeatScheduler() {
        ThreadFactory namedFactory = createNamedPlatformThreadFactory("sse-heartbeat-", true);
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(
                HEARTBEAT_CORE_POOL_SIZE,
                namedFactory,
                new ThreadPoolExecutor.DiscardPolicy());
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }

    /**
     * 注册 IM 渠道入站消息异步分发执行器（Java 21 命名虚拟线程 + 有界并发护栏，严禁阻塞长连接收帧线程）。
     *
     * @return 有界虚拟线程执行器实例
     */
    @Bean(name = "channelExecutor", destroyMethod = "shutdown")
    public ExecutorService channelExecutor() {
        return createBoundedVirtualExecutor("channel-ingress-", CHANNEL_MAX_CONCURRENCY);
    }

    /**
     * 注册 IM 渠道长连接心跳与指数退避重连调度线程池。
     *
     * @return 定时调度线程池实例
     */
    @Bean(name = "channelHeartbeatScheduler", destroyMethod = "shutdownNow")
    public ScheduledExecutorService channelHeartbeatScheduler() {
        ThreadFactory namedFactory = createNamedPlatformThreadFactory("channel-heartbeat-", true);
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(
                CHANNEL_HEARTBEAT_CORE_POOL_SIZE,
                namedFactory,
                new ThreadPoolExecutor.DiscardPolicy());
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }

    /**
     * 创建带命名虚拟线程工厂与并发上限护栏的 {@link ExecutorService}。
     */
    static ExecutorService createBoundedVirtualExecutor(String namePrefix, int maxConcurrency) {
        ThreadFactory virtualFactory = Thread.ofVirtual().name(namePrefix, 1).factory();
        ExecutorService delegate = Executors.newThreadPerTaskExecutor(virtualFactory);
        return new BoundedVirtualExecutorService(namePrefix, delegate, maxConcurrency);
    }

    /**
     * 创建具有业务含义前缀的平台线程工厂，用于定时调度线程排查堆栈。
     */
    private static ThreadFactory createNamedPlatformThreadFactory(String prefix, boolean daemon) {
        AtomicInteger counter = new AtomicInteger(1);
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + counter.getAndIncrement());
            thread.setDaemon(daemon);
            return thread;
        };
    }

    /**
     * 有界并发虚拟线程执行器包装：超出并发上限时立即抛出 {@link RejectedExecutionException} 实施背压。
     */
    private static final class BoundedVirtualExecutorService extends AbstractExecutorService {

        private final String namePrefix;
        private final ExecutorService delegate;
        private final Semaphore permits;

        private BoundedVirtualExecutorService(String namePrefix, ExecutorService delegate, int maxConcurrency) {
            this.namePrefix = namePrefix;
            this.delegate = delegate;
            this.permits = new Semaphore(Math.max(1, maxConcurrency));
        }

        @Override
        public void execute(Runnable command) {
            Objects.requireNonNull(command, "command must not be null");
            if (delegate.isShutdown()) {
                throw new RejectedExecutionException("Executor already shut down: " + namePrefix);
            }
            if (!permits.tryAcquire()) {
                throw new RejectedExecutionException("Virtual executor concurrency limit reached: " + namePrefix);
            }
            try {
                delegate.execute(() -> {
                    try {
                        command.run();
                    } finally {
                        permits.release();
                    }
                });
            } catch (RuntimeException | Error ex) {
                permits.release();
                throw ex;
            }
        }

        @Override
        public void shutdown() {
            delegate.shutdown();
        }

        @Override
        public List<Runnable> shutdownNow() {
            return delegate.shutdownNow();
        }

        @Override
        public boolean isShutdown() {
            return delegate.isShutdown();
        }

        @Override
        public boolean isTerminated() {
            return delegate.isTerminated();
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
            return delegate.awaitTermination(timeout, unit);
        }
    }
}
