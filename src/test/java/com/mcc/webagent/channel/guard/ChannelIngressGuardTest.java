package com.mcc.webagent.channel.guard;

import com.mcc.webagent.channel.guard.ChannelIngressGuard.GroupLimitKind;
import com.mcc.webagent.channel.guard.ChannelIngressGuard.PendingClarifyState;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.po.ChannelTaskPO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * {@link ChannelIngressGuard} 单元测试：覆盖 JVM 有界 TTL 去重、64 分段窗口锁、
 * 120s JVM {@link PendingClarifyState} 缓存及 Redis Hash 群小时限流。
 *
 * @author web-agent
 * @since 2026-12-05
 */
class ChannelIngressGuardTest {

    private WebAgentProperties properties;
    private StringRedisTemplate redisTemplate;
    private HashOperations<String, Object, Object> hashOps;
    private ChannelIngressGuard guard;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        properties = new WebAgentProperties();
        properties.getChannel().setGroupHourlyChatLimit(60);
        properties.getChannel().setGroupHourlyPptLimit(5);
        properties.getChannel().setGroupHourlyWebLimit(3);

        redisTemplate = mock(StringRedisTemplate.class);
        hashOps = mock(HashOperations.class);
        when(redisTemplate.opsForHash()).thenReturn(hashOps);

        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(redisTemplate);

        guard = new ChannelIngressGuard(properties, provider);
    }

    @Test
    void eventDedupShouldRejectWithinTtlAllowAfterExpiryAndEvictExpiredBeforeActive() {
        long t0 = 1_000_000L;

        // 1. 首次通过，15 分钟 TTL 内重复拦截，过期后再次放行
        assertTrue(guard.tryAcquireEventDedup("feishu", "evt_1", t0, 10));
        assertFalse(guard.tryAcquireEventDedup("feishu", "evt_1", t0 + 1_000L, 10));
        assertTrue(guard.tryAcquireEventDedup("qq_bot", "evt_1", t0 + 1_000L, 10), "不同渠道独立去重");
        assertTrue(guard.tryAcquireEventDedup("feishu", "evt_1", t0 + ChannelIngressGuard.EVENT_DEDUP_TTL_MS, 10));

        // 2. 空白 eventId 始终放行
        assertTrue(guard.tryAcquireEventDedup("feishu", "   ", t0, 10));
        assertTrue(guard.tryAcquireEventDedup("feishu", null, t0, 10));

        // 3. 达到容量上限时优先清理过期条目，绝不误清活跃 key
        ChannelIngressGuard boundedGuard = new ChannelIngressGuard(properties, null);
        long base = 5_000_000L;
        assertTrue(boundedGuard.tryAcquireEventDedup("feishu", "old_1", base, 3));
        assertTrue(boundedGuard.tryAcquireEventDedup("feishu", "old_2", base, 3));
        long activeTime = base + ChannelIngressGuard.EVENT_DEDUP_TTL_MS - 1_000L;
        assertTrue(boundedGuard.tryAcquireEventDedup("feishu", "active_1", activeTime, 3));

        // 在 old_1 / old_2 过期而 active_1 仍活跃时写入新事件 → 应仅清理 old_1/old_2，保留 active_1
        long afterOldExpired = base + ChannelIngressGuard.EVENT_DEDUP_TTL_MS + 100L;
        assertTrue(boundedGuard.tryAcquireEventDedup("feishu", "new_1", afterOldExpired, 3));
        assertFalse(boundedGuard.tryAcquireEventDedup("feishu", "active_1", afterOldExpired, 3),
                "活跃 key 不应被过期淘汰误清");
        assertEquals(2, boundedGuard.eventDedupSize());

        // 4. 全活跃超限时仅按最老条目淘汰，不清空全部
        assertTrue(boundedGuard.tryAcquireEventDedup("feishu", "new_2", afterOldExpired + 10L, 3));
        assertTrue(boundedGuard.tryAcquireEventDedup("feishu", "new_3", afterOldExpired + 20L, 3));
        assertFalse(boundedGuard.tryAcquireEventDedup("feishu", "new_3", afterOldExpired + 25L, 3));
        assertTrue(boundedGuard.eventDedupSize() <= 3);
    }

    @Test
    void stripedWindowLockShouldSerializeSameWindowAndAllowReleaseAndConcurrency() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);

            String winKey = ChannelIngressGuard.buildWindowKey("feishu", "cli_1", "group", "grp_1");
            Future<Boolean> first = pool.submit(() -> guard.executeWithWindowLock(winKey, 500L, () -> {
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));

            assertTrue(entered.await(2, TimeUnit.SECONDS));

            // 同窗口竞争超时返回 false 且不执行回调
            AtomicBoolean secondRan = new AtomicBoolean(false);
            boolean acquiredSecond = guard.executeWithWindowLock(winKey, 30L, () -> secondRan.set(true));
            assertFalse(acquiredSecond);
            assertFalse(secondRan.get());

            // 释放后再次获取应成功
            release.countDown();
            assertTrue(first.get(2, TimeUnit.SECONDS));

            AtomicBoolean thirdRan = new AtomicBoolean(false);
            assertTrue(guard.executeWithWindowLock(winKey, 100L, () -> thirdRan.set(true)));
            assertTrue(thirdRan.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void clarifyCacheShouldSupportSaveConsumeExpiryClearAndBoundedEviction() {
        long t0 = 2_000_000L;
        String key = ChannelIngressGuard.buildClarifyKey("feishu", "cli_1", "dm", "ou_1", "ou_1");
        PendingClarifyState state = new PendingClarifyState("把 PPT 换主题", "CONTINUE_TASK", List.of(1, 3));

        guard.saveClarifyState(key, state, t0, 10);

        // 有效期内消费一次成功，再次消费为空（一次性原子消费）
        PendingClarifyState consumed = guard.consumeClarifyState(key, t0 + 10_000L);
        assertNotNull(consumed);
        assertEquals("把 PPT 换主题", consumed.originalText());
        assertEquals(List.of(1, 3), consumed.candidateSeqs());
        assertNull(guard.consumeClarifyState(key, t0 + 10_001L));

        // 超过 120s TTL 后消费返回 null
        guard.saveClarifyState(key, state, t0, 10);
        assertNull(guard.consumeClarifyState(key, t0 + ChannelIngressGuard.CLARIFY_TTL_MS));

        // 主动清理
        guard.saveClarifyState(key, state, t0, 10);
        guard.clearClarifyState(key);
        assertEquals(0, guard.clarifySize());

        // 达到容量上限时优先清理过期条目
        guard.saveClarifyState("k_old", state, t0, 2);
        guard.saveClarifyState("k_active", state, t0 + 100_000L, 2);
        guard.saveClarifyState("k_new", state, t0 + ChannelIngressGuard.CLARIFY_TTL_MS + 1L, 2);
        assertEquals(2, guard.clarifySize());
        assertNotNull(guard.consumeClarifyState("k_active", t0 + ChannelIngressGuard.CLARIFY_TTL_MS + 2L));

        // 候选匹配：支持 #1 / 纯数字 / 第N个 / 唯一标题关键词，拒绝非候选与歧义关键词
        ChannelTaskPO t1 = new ChannelTaskPO();
        t1.setTaskSeq(1);
        t1.setTitle("咖啡品牌发布会");
        ChannelTaskPO t3 = new ChannelTaskPO();
        t3.setTaskSeq(3);
        t3.setTitle("四六级考试指导");
        List<ChannelTaskPO> tasks = List.of(t1, t3);
        assertEquals(1, ChannelIngressGuard.matchClarifyCandidate("#1", List.of(1, 3), tasks));
        assertEquals(3, ChannelIngressGuard.matchClarifyCandidate("3", List.of(1, 3), tasks));
        assertEquals(3, ChannelIngressGuard.matchClarifyCandidate("第 3 个", List.of(1, 3), tasks));
        assertEquals(1, ChannelIngressGuard.matchClarifyCandidate("咖啡", List.of(1, 3), tasks));
        assertNull(ChannelIngressGuard.matchClarifyCandidate("#2", List.of(1, 3), tasks));
    }

    @Test
    void groupHourlyLimitShouldUseSingleRedisHashWith2hTtlAndGracefulFallback() {
        // 1. chat 首次计数为 1 → 写 Hash field "chat" 并设 2h TTL
        when(hashOps.increment(startsWith("channel:group:limit:"), eq("chat"), eq(1L))).thenReturn(1L);
        assertTrue(guard.checkAndIncrementGroupLimit(GroupLimitKind.CHAT, "qq_bot", "grp_9"));
        verify(hashOps).increment(matches("^channel:group:limit:\\d{10}:qq_bot:grp_9$"), eq("chat"), eq(1L));
        verify(redisTemplate).expire(matches("^channel:group:limit:\\d{10}:qq_bot:grp_9$"), eq(Duration.ofHours(2)));

        // 2. ppt 计数在限额内（第 5 次允许，不重复 expire）与超限（第 6 次拦截）
        clearInvocations(redisTemplate, hashOps);
        when(hashOps.increment(startsWith("channel:group:limit:"), eq("ppt"), eq(1L))).thenReturn(5L, 6L);
        assertTrue(guard.checkAndIncrementGroupLimit(GroupLimitKind.PPT, "feishu", "oc_1"));
        assertFalse(guard.checkAndIncrementGroupLimit(GroupLimitKind.PPT, "feishu", "oc_1"));
        verify(redisTemplate, never()).expire(anyString(), any(Duration.class));

        // 3. web 维度使用 field "web"
        when(hashOps.increment(startsWith("channel:group:limit:"), eq("web"), eq(1L))).thenReturn(4L);
        assertFalse(guard.checkAndIncrementGroupLimit(GroupLimitKind.WEB, "feishu", "oc_1"));

        // 4. Redis 异常或不可用时降级放行
        when(hashOps.increment(anyString(), eq("chat"), eq(1L))).thenThrow(new RuntimeException("redis down"));
        assertTrue(guard.checkAndIncrementGroupLimit(GroupLimitKind.CHAT, "feishu", "oc_1"));

        ChannelIngressGuard noRedisGuard = new ChannelIngressGuard(properties, null);
        assertTrue(noRedisGuard.checkAndIncrementGroupLimit(GroupLimitKind.WEB, "feishu", "oc_1"));
    }
}
