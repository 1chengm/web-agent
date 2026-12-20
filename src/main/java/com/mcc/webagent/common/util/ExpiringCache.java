package com.mcc.webagent.common.util;

import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * 线程安全的有界 TTL 内存缓存（支持自定义时钟注入以便单测，不依赖 Redis）。
 * 容量达上限时优先清理已过期条目，若仍满则按最早过期时间淘汰，避免误清活跃条目。
 *
 * @param <V> 缓存值类型
 * @author web-agent
 * @since 2026-12-06
 */
public final class ExpiringCache<V> {

    private record Entry<V>(V value, long expiresAtMs) {
        boolean isExpired(long nowMs) {
            return expiresAtMs <= nowMs;
        }
    }

    private final int maxCapacity;
    private final LongSupplier clock;
    private final ConcurrentHashMap<String, Entry<V>> entries = new ConcurrentHashMap<>(64);

    public ExpiringCache(int maxCapacity) {
        this(maxCapacity, System::currentTimeMillis);
    }

    public ExpiringCache(int maxCapacity, LongSupplier clock) {
        this.maxCapacity = Math.max(1, maxCapacity);
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public void put(String key, V value, long ttlMs) {
        if (key == null || value == null || ttlMs <= 0L) {
            return;
        }
        long now = clock.getAsLong();
        if (!entries.containsKey(key)) {
            evictIfFull(now);
        }
        entries.put(key, new Entry<>(value, now + ttlMs));
    }

    public boolean putIfAbsent(String key, V value, long ttlMs) {
        if (key == null || value == null || ttlMs <= 0L) {
            return false;
        }
        long now = clock.getAsLong();
        Entry<V> current = entries.get(key);
        if (current != null && !current.isExpired(now)) {
            return false;
        }
        evictIfFull(now);
        AtomicBoolean inserted = new AtomicBoolean(false);
        entries.compute(key, (k, existing) -> {
            if (existing != null && !existing.isExpired(now)) {
                return existing;
            }
            inserted.set(true);
            return new Entry<>(value, now + ttlMs);
        });
        return inserted.get();
    }

    public V get(String key) {
        if (key == null) {
            return null;
        }
        Entry<V> entry = entries.get(key);
        if (entry == null) {
            return null;
        }
        if (entry.isExpired(clock.getAsLong())) {
            entries.remove(key, entry);
            return null;
        }
        return entry.value();
    }

    public V remove(String key) {
        if (key == null) {
            return null;
        }
        Entry<V> removed = entries.remove(key);
        return (removed == null || removed.isExpired(clock.getAsLong())) ? null : removed.value();
    }

    public V computeIfAbsentOrExpired(String key, long ttlMs, Supplier<V> supplier) {
        Objects.requireNonNull(key, "key must not be null");
        Objects.requireNonNull(supplier, "supplier must not be null");
        long now = clock.getAsLong();
        Entry<V> current = entries.get(key);
        if (current != null && !current.isExpired(now)) {
            return current.value();
        }
        evictIfFull(now);
        return entries.compute(key, (k, existing) -> {
            if (existing != null && !existing.isExpired(now)) {
                return existing;
            }
            return new Entry<>(Objects.requireNonNull(supplier.get(), "supplier returned null"), now + ttlMs);
        }).value();
    }

    public int size() {
        return entries.size();
    }

    private void evictIfFull(long now) {
        if (entries.size() < maxCapacity) {
            return;
        }
        entries.entrySet().removeIf(e -> e.getValue().isExpired(now));
        int currentSize = entries.size();
        if (currentSize < maxCapacity) {
            return;
        }
        int toRemove = Math.max(1, currentSize - maxCapacity + Math.max(1, maxCapacity / 10));
        entries.entrySet().stream()
                .sorted(Comparator.comparingLong(e -> e.getValue().expiresAtMs()))
                .limit(toRemove)
                .map(Map.Entry::getKey)
                .toList()
                .forEach(entries::remove);
    }
}
