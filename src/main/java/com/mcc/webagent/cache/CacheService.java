package com.mcc.webagent.cache;

import com.mcc.webagent.common.enums.LuaScriptTypeEnum;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 统一缓存与 Redis 原子操作门面接口，屏蔽底层 {@code StringRedisTemplate} 与 Lua 脚本加载细节，
 * 便于后续统一扩展监控、键前缀、序列化策略或替换实现。
 *
 * @author mcc
 * @since 2026-12-06
 */
public interface CacheService {

    /**
     * 读取字符串键值。
     */
    String get(String key);

    /**
     * 写入字符串键值并设置过期时长。
     */
    void set(String key, String value, Duration ttl);

    /**
     * 仅当键不存在时写入并设置过期时长（分布式互斥 / 冷却锁 / 防重）。
     */
    boolean setIfAbsent(String key, String value, Duration ttl);

    /**
     * 原子递增 1；若递增后为首次创建（值为 1）且 {@code ttlOnFirst != null}，同步设置过期时间。
     */
    Long increment(String key, Duration ttlOnFirst);

    /**
     * 删除指定键。
     */
    boolean delete(String key);

    /**
     * 为指定键设置过期时长。
     */
    boolean expire(String key, Duration ttl);

    /**
     * 批量写入 Hash 字段并在 {@code ttl != null} 时设置键过期时长。
     */
    void hPutAll(String key, Map<String, String> fields, Duration ttl);

    /**
     * Hash 指定字段原子递增；首次创建（值为 {@code delta}）且 {@code ttlOnFirst != null} 时设置键过期时长。
     */
    Long hIncrement(String key, String field, long delta, Duration ttlOnFirst);

    /**
     * 删除 Hash 中的一个或多个字段。
     */
    void hDelete(String key, String... fields);

    /**
     * 执行预注册的 Lua 原子脚本。
     */
    <T> T execute(LuaScriptTypeEnum scriptType, List<String> keys, Object... args);

    /**
     * 向 Redis Stream 追加事件记录，并按近似上限裁剪与刷新过期时长。
     */
    void streamAdd(String key, Map<String, String> fields, long maxLen, Duration ttl);

    /**
     * 读取 Redis Stream 中的全部历史记录（每条记录以字段映射返回）。
     */
    List<Map<String, String>> streamRange(String key);
}
