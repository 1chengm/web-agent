package com.mcc.webagent.agent.sandbox;

import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.config.WebAgentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * 单用户级 Docker 沙箱并发互斥锁。
 * 生产环境基于 Redis + Lua 脚本实现分布式互斥；离线单测无 Redis 时自动降级为 JVM 本地信号量。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Component
public class UserSandboxLock {

    private static final Logger logger = LoggerFactory.getLogger(UserSandboxLock.class);

    /**
     * 抢锁轮询休眠间隔（毫秒）。
     */
    private static final long POLL_INTERVAL_MS = 500L;

    /**
     * 分布式锁最小租约时长（秒）。
     */
    private static final int MIN_TTL_SECONDS = 60;

    /**
     * 校验锁持有者令牌一致后再删除的 Lua 原子解锁脚本。
     */
    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final WebAgentProperties.Sandbox sandboxProps;
    private final StringRedisTemplate redisTemplate;
    private final Map<Long, Semaphore> localFallbackLocks = new ConcurrentHashMap<>(16);

    /**
     * 可自动释放的沙箱互斥锁租约句柄。
     */
    public interface LockHandle extends AutoCloseable {

        /**
         * 释放当前持有的用户沙箱互斥锁。
         */
        @Override
        void close();
    }

    @Autowired
    public UserSandboxLock(
            WebAgentProperties properties,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider) {
        this(properties.getSandbox(), redisTemplateProvider.getIfAvailable());
    }

    public UserSandboxLock(WebAgentProperties.Sandbox sandboxProps, StringRedisTemplate redisTemplate) {
        this.sandboxProps = sandboxProps;
        this.redisTemplate = redisTemplate;
    }

    /**
     * 获取指定用户的沙箱并发互斥锁，在等待超时前支持响应取消信号。
     *
     * @param userId    所属用户 ID
     * @param cancelled 轮次取消状态探针
     * @return 可自动关闭释放的锁句柄
     */
    public LockHandle acquire(Long userId, BooleanSupplier cancelled) {
        int waitSeconds = Math.max(1, sandboxProps.getLockWaitSeconds());
        int ttlSeconds = Math.max(MIN_TTL_SECONDS, sandboxProps.getLockTtlSeconds());
        long deadlineMs = System.currentTimeMillis() + waitSeconds * 1000L;

        if (redisTemplate == null) {
            return acquireLocal(userId, deadlineMs, cancelled);
        }

        String key = RedisKeyConstant.buildUserSandboxLockKey(userId);
        String token = UUID.randomUUID().toString();
        Duration ttl = Duration.ofSeconds(ttlSeconds);

        while (true) {
            checkNotCancelled(cancelled);
            Boolean acquired = redisTemplate.opsForValue().setIfAbsent(key, token, ttl);
            if (Boolean.TRUE.equals(acquired)) {
                return () -> releaseRedis(key, token);
            }
            if (System.currentTimeMillis() >= deadlineMs) {
                throw new IllegalStateException("当前用户已有正在运行的构建沙箱，请稍后重试");
            }
            sleepBriefly();
        }
    }

    /**
     * 离线无 Redis 环境下的本地信号量降级加锁。
     */
    private LockHandle acquireLocal(Long userId, long deadlineMs, BooleanSupplier cancelled) {
        int permits = Math.max(1, sandboxProps.getMaxConcurrentPerUser());
        Semaphore sem = localFallbackLocks.computeIfAbsent(userId, k -> new Semaphore(permits, true));
        while (true) {
            checkNotCancelled(cancelled);
            try {
                if (sem.tryAcquire(POLL_INTERVAL_MS, TimeUnit.MILLISECONDS)) {
                    return sem::release;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("等待用户沙箱锁时被中断", e);
            }
            if (System.currentTimeMillis() >= deadlineMs) {
                throw new IllegalStateException("当前用户已有正在运行的构建沙箱");
            }
        }
    }

    private void releaseRedis(String key, String token) {
        try {
            redisTemplate.execute(RELEASE_SCRIPT, List.of(key), token);
        } catch (Exception e) {
            logger.warn("释放用户沙箱 Redis 锁失败, key={}, error={}", key, e.getMessage());
        }
    }

    private static void checkNotCancelled(BooleanSupplier cancelled) {
        if (cancelled != null && cancelled.getAsBoolean()) {
            throw new IllegalStateException("等待用户沙箱锁期间构建已取消");
        }
    }

    private static void sleepBriefly() {
        try {
            Thread.sleep(POLL_INTERVAL_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待用户沙箱锁时被中断", e);
        }
    }
}
