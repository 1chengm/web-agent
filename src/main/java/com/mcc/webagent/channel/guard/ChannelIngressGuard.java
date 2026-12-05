package com.mcc.webagent.channel.guard;

import com.mcc.webagent.channel.router.ChannelCommandRouter;
import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.po.ChannelTaskPO;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.ToLongFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * IM 入站防护与状态门卫组件（严禁依赖 {@code service.*} / {@code manager.*} / {@code mapper.*}）：
 * <ul>
 *   <li>JVM 有界 TTL 入站事件去重（默认 15 分钟 TTL、上限 10,000 条，优先淘汰过期条目）；</li>
 *   <li>64 分段 {@link ReentrantLock} 聊天窗口串行锁（带 {@code tryLock} 超时保护，零 Redis 锁往返与 {@code Thread.sleep}）；</li>
 *   <li>JVM 有界 120s {@link PendingClarifyState} 歧义反问续接缓存（直接存内存对象，零 JSON 序列化开销）；</li>
 *   <li>群聊每小时频控：统一收敛至单个 Redis Hash {@code channel:group:limit:{yyyyMMddHH}:{channel}:{groupId}}
 *       （field 为 {@code chat} / {@code ppt} / {@code web}，首次写入设 2h TTL）。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Component
@RequiredArgsConstructor
public class ChannelIngressGuard {

    private static final Logger logger = LoggerFactory.getLogger(ChannelIngressGuard.class);

    public static final int CLARIFY_TTL_SECONDS = 120;

    static final long EVENT_DEDUP_TTL_MS = Duration.ofMinutes(15).toMillis();
    static final int EVENT_DEDUP_MAX_CAPACITY = 10_000;
    static final int WINDOW_LOCK_STRIPES = 64;
    static final long WINDOW_LOCK_WAIT_MS = 150L;
    static final long CLARIFY_TTL_MS = Duration.ofSeconds(CLARIFY_TTL_SECONDS).toMillis();
    static final int CLARIFY_MAX_CAPACITY = 2_000;
    static final long GROUP_RATE_LIMIT_TTL_HOURS = 2L;

    private static final DateTimeFormatter HOUR_BUCKET_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHH");
    private static final Pattern CLARIFY_BARE_SEQ_PATTERN =
            Pattern.compile("^(?:第|选|选择|任务)?\\s*([1-9]\\d{0,4})\\s*(?:个|号)?$");

    private final WebAgentProperties properties;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;

    private final ConcurrentHashMap<String, Long> eventDedupMap = new ConcurrentHashMap<>(256);
    private final ConcurrentHashMap<String, ClarifyEntry> clarifyMap = new ConcurrentHashMap<>(64);
    private final ReentrantLock[] windowLockStripes = createLockStripes();

    /**
     * 群聊每小时频控维度及对应的 Redis Hash field 名。
     */
    public enum GroupLimitKind {
        CHAT("chat"),
        PPT("ppt"),
        WEB("web");

        private final String hashField;

        GroupLimitKind(String hashField) {
            this.hashField = hashField;
        }

        public String getHashField() {
            return hashField;
        }
    }

    /**
     * 120s 多任务歧义澄清（CLARIFY）暂存状态。
     */
    public record PendingClarifyState(
            String originalText,
            String originalAction,
            List<Integer> candidateSeqs) {

        public PendingClarifyState {
            candidateSeqs = candidateSeqs != null ? List.copyOf(candidateSeqs) : Collections.emptyList();
        }
    }

    private record ClarifyEntry(PendingClarifyState state, long expiresAtMs) {
    }

    /**
     * 构造聊天窗口分段锁路由键。
     */
    public static String buildWindowKey(String channelType, String appId, String chatScope, String externalChatId) {
        String safeAppId = appId != null ? appId : "";
        return channelType + ":" + safeAppId + ":" + chatScope + ":" + externalChatId;
    }

    /**
     * 构造按窗口与发送者隔离的 CLARIFY 缓存键。
     */
    public static String buildClarifyKey(
            String channelType,
            String appId,
            String chatScope,
            String externalChatId,
            String externalUserId) {
        return buildWindowKey(channelType, appId, chatScope, externalChatId)
                + ":" + (externalUserId != null ? externalUserId : "");
    }

    /**
     * 尝试登记入站事件幂等去重；首次出现或已过期返回 {@code true}，有效期内重复返回 {@code false}。
     */
    public boolean tryAcquireEventDedup(String channelType, String eventId) {
        return tryAcquireEventDedup(channelType, eventId, System.currentTimeMillis(), EVENT_DEDUP_MAX_CAPACITY);
    }

    boolean tryAcquireEventDedup(String channelType, String eventId, long nowMs, int maxCapacity) {
        if (!StringUtils.hasText(eventId)) {
            return true;
        }
        String dedupKey = (channelType != null ? channelType : "") + ":" + eventId.trim();
        evictExpiredThenOldest(eventDedupMap, maxCapacity, nowMs, Long::longValue);
        AtomicBoolean acquired = new AtomicBoolean(false);
        eventDedupMap.compute(dedupKey, (key, existingExpiry) -> {
            if (existingExpiry == null || existingExpiry <= nowMs) {
                acquired.set(true);
                return nowMs + EVENT_DEDUP_TTL_MS;
            }
            return existingExpiry;
        });
        return acquired.get();
    }

    /**
     * 在 64 分段 {@link ReentrantLock} 窗口锁保护下执行回调；超时未拿到锁返回 {@code false}。
     */
    public boolean executeWithWindowLock(String windowKey, Runnable action) {
        return executeWithWindowLock(windowKey, WINDOW_LOCK_WAIT_MS, action);
    }

    boolean executeWithWindowLock(String windowKey, long waitMs, Runnable action) {
        ReentrantLock lock = lockForWindow(windowKey);
        boolean locked;
        try {
            locked = lock.tryLock(Math.max(0L, waitMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (!locked) {
            return false;
        }
        try {
            action.run();
            return true;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 保存 120s 有效的 {@link PendingClarifyState}。
     */
    public void saveClarifyState(String clarifyKey, PendingClarifyState state) {
        saveClarifyState(clarifyKey, state, System.currentTimeMillis(), CLARIFY_MAX_CAPACITY);
    }

    void saveClarifyState(String clarifyKey, PendingClarifyState state, long nowMs, int maxCapacity) {
        if (!StringUtils.hasText(clarifyKey) || state == null) {
            return;
        }
        evictExpiredThenOldest(clarifyMap, maxCapacity, nowMs, ClarifyEntry::expiresAtMs);
        clarifyMap.put(clarifyKey, new ClarifyEntry(state, nowMs + CLARIFY_TTL_MS));
    }

    /**
     * 原子消费并移除未过期的 {@link PendingClarifyState}；不存在或已过期返回 {@code null}。
     */
    public PendingClarifyState consumeClarifyState(String clarifyKey) {
        return consumeClarifyState(clarifyKey, System.currentTimeMillis());
    }

    PendingClarifyState consumeClarifyState(String clarifyKey, long nowMs) {
        if (!StringUtils.hasText(clarifyKey)) {
            return null;
        }
        ClarifyEntry entry = clarifyMap.remove(clarifyKey);
        if (entry == null || entry.expiresAtMs() <= nowMs) {
            return null;
        }
        return entry.state();
    }

    /**
     * 主动清理指定窗口用户的待确认 CLARIFY 状态（如 {@code /new} 重置窗口时）。
     */
    public void clearClarifyState(String clarifyKey) {
        if (StringUtils.hasText(clarifyKey)) {
            clarifyMap.remove(clarifyKey);
        }
    }

    /**
     * 将用户在 120s 歧义反问后的回复（{@code #1} / {@code 1} / 任务标题关键词）匹配至候选编号。
     */
    public static Integer matchClarifyCandidate(
            String replyText,
            List<Integer> candidateSeqs,
            List<ChannelTaskPO> recentTasks) {
        if (!StringUtils.hasText(replyText) || candidateSeqs == null || candidateSeqs.isEmpty()) {
            return null;
        }
        String trimmed = replyText.trim();
        Integer explicit = ChannelCommandRouter.parseExplicitTaskSeq(trimmed);
        if (explicit != null && candidateSeqs.contains(explicit)) {
            return explicit;
        }
        Matcher bareMatcher = CLARIFY_BARE_SEQ_PATTERN.matcher(trimmed);
        if (bareMatcher.matches()) {
            try {
                int seq = Integer.parseInt(bareMatcher.group(1));
                if (candidateSeqs.contains(seq)) {
                    return seq;
                }
            } catch (NumberFormatException ignored) {
                // ignore
            }
        }
        if (trimmed.length() >= 2 && recentTasks != null) {
            String lower = trimmed.toLowerCase(Locale.ROOT);
            Integer uniqueMatch = null;
            for (Integer seq : candidateSeqs) {
                for (ChannelTaskPO task : recentTasks) {
                    if (task != null && seq.equals(task.getTaskSeq()) && StringUtils.hasText(task.getTitle())) {
                        String titleLower = task.getTitle().trim().toLowerCase(Locale.ROOT);
                        if (titleLower.contains(lower) || lower.contains(titleLower)) {
                            if (uniqueMatch != null) {
                                return null;
                            }
                            uniqueMatch = seq;
                        }
                    }
                }
            }
            return uniqueMatch;
        }
        return null;
    }

    /**
     * 检查并递增 IM 群聊每小时频控计数器（Redis Hash {@code channel:group:limit:{yyyyMMddHH}:{channel}:{groupId}}）。
     *
     * @param kind        频控维度（CHAT / PPT / WEB）
     * @param channelCode 渠道编码
     * @param groupId     外部群 ID
     * @return 未超限或 Redis 降级放行时返回 {@code true}，超限返回 {@code false}
     */
    public boolean checkAndIncrementGroupLimit(GroupLimitKind kind, String channelCode, String groupId) {
        int limit = switch (kind) {
            case PPT -> properties.getChannel().getGroupHourlyPptLimit();
            case WEB -> properties.getChannel().getGroupHourlyWebLimit();
            case CHAT -> properties.getChannel().getGroupHourlyChatLimit();
        };
        if (limit <= 0) {
            return true;
        }
        StringRedisTemplate redis = getRedisOrNull();
        if (redis == null) {
            return true;
        }
        try {
            HashOperations<String, Object, Object> hashOps = redis.opsForHash();
            if (hashOps == null) {
                return true;
            }
            String hourBucket = HOUR_BUCKET_FORMATTER.format(OffsetDateTime.now());
            String key = RedisKeyConstant.buildChannelGroupLimitKey(hourBucket, channelCode, groupId);
            Long count = hashOps.increment(key, kind.getHashField(), 1L);
            if (count != null && count == 1L) {
                redis.expire(key, Duration.ofHours(GROUP_RATE_LIMIT_TTL_HOURS));
            }
            return count == null || count <= limit;
        } catch (Exception e) {
            logger.warn("检查 IM 群聊小时频控异常（降级放行）：{}", e.getMessage());
            return true;
        }
    }

    int eventDedupSize() {
        return eventDedupMap.size();
    }

    int clarifySize() {
        return clarifyMap.size();
    }

    private ReentrantLock lockForWindow(String windowKey) {
        int hash = windowKey != null ? windowKey.hashCode() : 0;
        return windowLockStripes[Math.floorMod(hash, WINDOW_LOCK_STRIPES)];
    }

    private StringRedisTemplate getRedisOrNull() {
        return redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null;
    }

    private static <K, V> void evictExpiredThenOldest(
            ConcurrentHashMap<K, V> map,
            int maxCapacity,
            long nowMs,
            ToLongFunction<V> expiryExtractor) {
        if (map.size() < maxCapacity) {
            return;
        }
        map.entrySet().removeIf(entry -> expiryExtractor.applyAsLong(entry.getValue()) <= nowMs);
        int currentSize = map.size();
        if (currentSize < maxCapacity) {
            return;
        }
        int targetToRemove = Math.max(1, currentSize - maxCapacity + Math.max(1, maxCapacity / 10));
        map.entrySet().stream()
                .sorted(Comparator.comparingLong(e -> expiryExtractor.applyAsLong(e.getValue())))
                .limit(targetToRemove)
                .map(Map.Entry::getKey)
                .toList()
                .forEach(map::remove);
    }

    private static ReentrantLock[] createLockStripes() {
        ReentrantLock[] stripes = new ReentrantLock[WINDOW_LOCK_STRIPES];
        for (int i = 0; i < WINDOW_LOCK_STRIPES; i++) {
            stripes[i] = new ReentrantLock();
        }
        return stripes;
    }
}
