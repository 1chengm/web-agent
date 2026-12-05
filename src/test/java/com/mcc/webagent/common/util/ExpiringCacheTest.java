package com.mcc.webagent.common.util;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link ExpiringCache} 单元测试：验证 TTL 过期、有界淘汰优先清过期不误清活跃项、以及各类原子操作。
 *
 * @author web-agent
 * @since 2026-12-06
 */
class ExpiringCacheTest {

    @Test
    void putIfAbsentShouldDeduplicateWithinTtlAndAllowAfterExpiry() {
        AtomicLong clock = new AtomicLong(1_000_000L);
        ExpiringCache<Boolean> cache = new ExpiringCache<>(10, clock::get);

        assertTrue(cache.putIfAbsent("evt_1", Boolean.TRUE, 60_000L));
        assertFalse(cache.putIfAbsent("evt_1", Boolean.TRUE, 60_000L));

        clock.addAndGet(59_999L);
        assertFalse(cache.putIfAbsent("evt_1", Boolean.TRUE, 60_000L));

        clock.addAndGet(1L);
        assertTrue(cache.putIfAbsent("evt_1", Boolean.TRUE, 60_000L));
    }

    @Test
    void putAndRemoveShouldRespectTtlAndConsumeOnce() {
        AtomicLong clock = new AtomicLong(2_000_000L);
        ExpiringCache<String> cache = new ExpiringCache<>(10, clock::get);

        cache.put("k1", "state-1", 120_000L);
        clock.addAndGet(60_000L);
        assertEquals("state-1", cache.remove("k1"));
        assertNull(cache.remove("k1"), "remove 应一次性消费");

        cache.put("k2", "state-2", 120_000L);
        clock.addAndGet(120_000L);
        assertNull(cache.remove("k2"), "已过期条目 remove 应返回 null");
    }

    @Test
    void computeIfAbsentOrExpiredShouldReuseActiveAndResetWhenExpired() {
        AtomicLong clock = new AtomicLong(3_000_000L);
        ExpiringCache<AtomicInteger> cache = new ExpiringCache<>(3, clock::get);

        assertEquals(1, cache.computeIfAbsentOrExpired("msg_a", 600_000L, () -> new AtomicInteger(0)).incrementAndGet());
        assertEquals(2, cache.computeIfAbsentOrExpired("msg_a", 600_000L, () -> new AtomicInteger(0)).incrementAndGet());
        assertEquals(1, cache.computeIfAbsentOrExpired("msg_b", 600_000L, () -> new AtomicInteger(0)).incrementAndGet());

        // msg_c 较晚写入，处于活跃期
        clock.addAndGet(599_000L);
        assertEquals(1, cache.computeIfAbsentOrExpired("msg_c", 600_000L, () -> new AtomicInteger(0)).incrementAndGet());
        assertEquals(3, cache.size());

        // msg_a / msg_b 过期后写入 msg_d → 仅清过期条目，活跃 msg_c 保持连续计数
        clock.addAndGet(1_100L);
        assertEquals(1, cache.computeIfAbsentOrExpired("msg_d", 600_000L, () -> new AtomicInteger(0)).incrementAndGet());
        assertEquals(2, cache.computeIfAbsentOrExpired("msg_c", 600_000L, () -> new AtomicInteger(0)).incrementAndGet(),
                "活跃 msg_c 不应被误清");
        assertEquals(2, cache.size());

        // 过期后的 msg_a 重新从 1 计数
        assertEquals(1, cache.computeIfAbsentOrExpired("msg_a", 600_000L, () -> new AtomicInteger(0)).incrementAndGet());
    }

    @Test
    void capacityOverflowWithAllActiveShouldEvictEarliestExpiringEntry() {
        AtomicLong clock = new AtomicLong(4_000_000L);
        ExpiringCache<String> cache = new ExpiringCache<>(2, clock::get);

        cache.put("early", "v1", 10_000L);
        cache.put("late", "v2", 50_000L);
        assertEquals(2, cache.size());

        // 满容量且均活跃，插入第 3 个应优先淘汰最早过期的 early
        cache.put("newest", "v3", 60_000L);
        assertEquals(2, cache.size());
        assertNull(cache.remove("early"));
        assertEquals("v2", cache.remove("late"));
        assertEquals("v3", cache.remove("newest"));
    }
}
