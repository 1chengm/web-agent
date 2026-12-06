package com.mcc.webagent.agent.sandbox;

import com.mcc.webagent.cache.CacheService;
import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.common.enums.LuaScriptTypeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * 单用户级 Docker 沙箱并发互斥锁，基于 {@link CacheService} 与 {@link LuaScriptTypeEnum#RELEASE_LOCK} 实现分布式互斥。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class UserSandboxLock {

    /**
     * 抢锁轮询休眠间隔（毫秒）。
     */
    private static final long POLL_INTERVAL_MS = 500L;

    /**
     * 分布式锁最小租约时长（秒）。
     */
    private static final int MIN_TTL_SECONDS = 60;

    private final WebAgentProperties properties;
    private final CacheService cacheService;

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

    /**
     * 获取指定用户的沙箱并发互斥锁，在等待超时前支持响应取消信号。
     *
     * @param userId    所属用户 ID
     * @param cancelled 轮次取消状态探针
     * @return 可自动关闭释放的锁句柄
     */
    public LockHandle acquire(Long userId, BooleanSupplier cancelled) {
        WebAgentProperties.Sandbox sandboxProps = properties.getSandbox();
        int waitSeconds = Math.max(1, sandboxProps.getLockWaitSeconds());
        int ttlSeconds = Math.max(MIN_TTL_SECONDS, sandboxProps.getLockTtlSeconds());
        long deadlineMs = System.currentTimeMillis() + waitSeconds * 1000L;

        String key = RedisKeyConstant.buildUserSandboxLockKey(userId);
        String token = UUID.randomUUID().toString();
        Duration ttl = Duration.ofSeconds(ttlSeconds);

        while (true) {
            checkNotCancelled(cancelled);
            if (cacheService.setIfAbsent(key, token, ttl)) {
                return () -> releaseRedis(key, token);
            }
            if (System.currentTimeMillis() >= deadlineMs) {
                throw new IllegalStateException("当前用户已有正在运行的构建沙箱，请稍后重试");
            }
            sleepBriefly();
        }
    }

    private void releaseRedis(String key, String token) {
        try {
            cacheService.execute(LuaScriptTypeEnum.RELEASE_LOCK, List.of(key), token);
        } catch (Exception e) {
            log.warn("释放用户沙箱 Redis 锁失败, key={}, error={}", key, e.getMessage());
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
