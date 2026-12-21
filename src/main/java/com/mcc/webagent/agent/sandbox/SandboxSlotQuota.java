package com.mcc.webagent.agent.sandbox;

import com.mcc.webagent.cache.CacheService;
import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.common.enums.LuaScriptTypeEnum;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * 基于单一 Redis Hash（{@link RedisKeyConstant#SANDBOX_SLOTS_KEY}）的全局沙箱并发配额控制：
 * 按引擎标识（{@code docker} / {@code agentrun} / 后续扩展引擎）统计存活租约，超限时快速拒绝而非阻塞轮询；
 * 每次抢占前通过 Lua 原子清理过期死租约，避免容器重启或异常退出造成配额泄漏。
 *
 * @author web-agent
 * @since 2026-12-22
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SandboxSlotQuota {

    /** 单个租约默认保护时长（25 分钟，覆盖最长工具调用 + 缓冲，正常结束时立即释放）。 */
    private static final long LEASE_TTL_MS = 25 * 60 * 1000L;

    private final CacheService cacheService;

    /**
     * 为指定沙箱引擎申请一个并发槽位；达到配额上限立即抛异常拒绝。
     */
    public SlotHandle acquire(String provider, int maxConcurrent) {
        int limit = Math.max(1, maxConcurrent);
        String field = provider + ":" + UUID.randomUUID();
        long nowMs = System.currentTimeMillis();
        long expireAtMs = nowMs + LEASE_TTL_MS;

        Long acquired = cacheService.execute(
                LuaScriptTypeEnum.ACQUIRE_SANDBOX_SLOT,
                List.of(RedisKeyConstant.SANDBOX_SLOTS_KEY),
                provider,
                field,
                String.valueOf(nowMs),
                String.valueOf(expireAtMs),
                String.valueOf(limit),
                String.valueOf(LEASE_TTL_MS));
        if (acquired == null || acquired != 1L) {
            throw new IllegalStateException("当前沙箱资源繁忙（" + provider + " 并发上限 " + limit + "），请稍后重试");
        }
        return () -> releaseQuietly(field);
    }

    private void releaseQuietly(String field) {
        try {
            cacheService.hDelete(RedisKeyConstant.SANDBOX_SLOTS_KEY, field);
        } catch (Exception e) {
            log.warn("释放沙箱并发槽位失败（租约到期后将自动回收）：field={}, err={}", field, e.getMessage());
        }
    }

    public interface SlotHandle extends AutoCloseable {

        @Override
        void close();
    }
}
