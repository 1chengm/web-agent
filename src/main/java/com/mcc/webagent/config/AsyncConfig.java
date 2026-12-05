package com.mcc.webagent.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 有界线程池配置类。
 * 严格遵循并发规范，通过 {@link ThreadPoolExecutor} 与 {@link ScheduledThreadPoolExecutor} 显式创建线程池，
 * 避免无界队列引发 OOM。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Configuration
public class AsyncConfig {

    /**
     * 对话轮次执行线程池核心线程数。
     */
    private static final int TURN_CORE_POOL_SIZE = 8;

    /**
     * 对话轮次执行线程池最大线程数。
     */
    private static final int TURN_MAX_POOL_SIZE = 64;

    /**
     * 非核心线程空闲存活时间（秒）。
     */
    private static final long TURN_KEEP_ALIVE_SECONDS = 60L;

    /**
     * 对话轮次任务有界队列容量。
     */
    private static final int TURN_QUEUE_CAPACITY = 256;

    /**
     * SSE 心跳调度线程池核心线程数。
     */
    private static final int HEARTBEAT_CORE_POOL_SIZE = 2;

    /**
     * IM 渠道入站分发线程池核心线程数。
     */
    private static final int CHANNEL_CORE_POOL_SIZE = 4;

    /**
     * IM 渠道入站分发线程池最大线程数。
     */
    private static final int CHANNEL_MAX_POOL_SIZE = 32;

    /**
     * IM 渠道入站分发线程池有界队列容量。
     */
    private static final int CHANNEL_QUEUE_CAPACITY = 256;

    /**
     * IM 渠道长连接心跳与重连调度线程池核心线程数。
     */
    private static final int CHANNEL_HEARTBEAT_CORE_POOL_SIZE = 2;

    /**
     * 注册对话轮次异步执行线程池。
     *
     * @return 有界线程池实例
     */
    @Bean(name = "turnExecutor", destroyMethod = "shutdown")
    public ExecutorService turnExecutor() {
        ThreadFactory namedFactory = createNamedThreadFactory("turn-worker-", true);
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                TURN_CORE_POOL_SIZE,
                TURN_MAX_POOL_SIZE,
                TURN_KEEP_ALIVE_SECONDS,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(TURN_QUEUE_CAPACITY),
                namedFactory,
                new ThreadPoolExecutor.AbortPolicy());
        executor.allowCoreThreadTimeOut(false);
        return executor;
    }

    /**
     * 注册 SSE 心跳保活定时调度线程池。
     *
     * @return 定时调度线程池实例
     */
    @Bean(name = "sseHeartbeatScheduler", destroyMethod = "shutdownNow")
    public ScheduledExecutorService sseHeartbeatScheduler() {
        ThreadFactory namedFactory = createNamedThreadFactory("sse-heartbeat-", true);
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(
                HEARTBEAT_CORE_POOL_SIZE,
                namedFactory,
                new ThreadPoolExecutor.DiscardPolicy());
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }

    /**
     * 注册 IM 渠道入站消息异步分发线程池（严禁阻塞长连接收帧线程）。
     *
     * @return 有界线程池实例
     */
    @Bean(name = "channelExecutor", destroyMethod = "shutdown")
    public ExecutorService channelExecutor() {
        ThreadFactory namedFactory = createNamedThreadFactory("channel-ingress-", true);
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                CHANNEL_CORE_POOL_SIZE,
                CHANNEL_MAX_POOL_SIZE,
                TURN_KEEP_ALIVE_SECONDS,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(CHANNEL_QUEUE_CAPACITY),
                namedFactory,
                new ThreadPoolExecutor.AbortPolicy());
        executor.allowCoreThreadTimeOut(false);
        return executor;
    }

    /**
     * 注册 IM 渠道长连接心跳与指数退避重连调度线程池。
     *
     * @return 定时调度线程池实例
     */
    @Bean(name = "channelHeartbeatScheduler", destroyMethod = "shutdownNow")
    public ScheduledExecutorService channelHeartbeatScheduler() {
        ThreadFactory namedFactory = createNamedThreadFactory("channel-heartbeat-", true);
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(
                CHANNEL_HEARTBEAT_CORE_POOL_SIZE,
                namedFactory,
                new ThreadPoolExecutor.DiscardPolicy());
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }

    /**
     * 创建具有业务含义前缀的线程工厂，便于线上排查堆栈。
     */
    private static ThreadFactory createNamedThreadFactory(String prefix, boolean daemon) {
        AtomicInteger counter = new AtomicInteger(1);
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + counter.getAndIncrement());
            thread.setDaemon(daemon);
            return thread;
        };
    }
}
