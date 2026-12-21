package com.mcc.webagent.cache;

import com.mcc.webagent.common.enums.LuaScriptTypeEnum;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于 {@link StringRedisTemplate} 与 {@link RedisLuaScriptManager} 的默认缓存服务实现。
 * 全项目仅本类直接持有 {@code StringRedisTemplate}，实现 Redis 访问的集中管控。
 *
 * @author mcc
 * @since 2026-12-06
 */
@Component
@RequiredArgsConstructor
public class RedisCacheServiceImpl implements CacheService {

    private final StringRedisTemplate stringRedisTemplate;
    private final RedisLuaScriptManager luaScriptManager;

    @Override
    public String get(String key) {
        return stringRedisTemplate.opsForValue().get(key);
    }

    @Override
    public void set(String key, String value, Duration ttl) {
        if (ttl != null) {
            stringRedisTemplate.opsForValue().set(key, value, ttl);
        } else {
            stringRedisTemplate.opsForValue().set(key, value);
        }
    }

    @Override
    public boolean setIfAbsent(String key, String value, Duration ttl) {
        Boolean ok = ttl != null
                ? stringRedisTemplate.opsForValue().setIfAbsent(key, value, ttl)
                : stringRedisTemplate.opsForValue().setIfAbsent(key, value);
        return Boolean.TRUE.equals(ok);
    }

    @Override
    public Long increment(String key, Duration ttlOnFirst) {
        Long count = stringRedisTemplate.opsForValue().increment(key);
        if (count != null && count == 1L && ttlOnFirst != null) {
            stringRedisTemplate.expire(key, ttlOnFirst);
        }
        return count;
    }

    @Override
    public boolean delete(String key) {
        return Boolean.TRUE.equals(stringRedisTemplate.delete(key));
    }

    @Override
    public boolean expire(String key, Duration ttl) {
        return ttl != null && Boolean.TRUE.equals(stringRedisTemplate.expire(key, ttl));
    }

    @Override
    public void hPutAll(String key, Map<String, String> fields, Duration ttl) {
        stringRedisTemplate.opsForHash().putAll(key, fields);
        if (ttl != null) {
            stringRedisTemplate.expire(key, ttl);
        }
    }

    @Override
    public Long hIncrement(String key, String field, long delta, Duration ttlOnFirst) {
        Long count = stringRedisTemplate.opsForHash().increment(key, field, delta);
        if (count != null && count == delta && ttlOnFirst != null) {
            stringRedisTemplate.expire(key, ttlOnFirst);
        }
        return count;
    }

    @Override
    public void hDelete(String key, String... fields) {
        if (fields != null && fields.length > 0) {
            stringRedisTemplate.opsForHash().delete(key, (Object[]) fields);
        }
    }

    @Override
    public <T> T execute(LuaScriptTypeEnum scriptType, List<String> keys, Object... args) {
        DefaultRedisScript<T> script = luaScriptManager.getScript(scriptType);
        return stringRedisTemplate.execute(script, keys, args);
    }

    @Override
    public void streamAdd(String key, Map<String, String> fields, long maxLen, Duration ttl) {
        RedisStreamCommands.XAddOptions options = RedisStreamCommands.XAddOptions.trim(
                RedisStreamCommands.TrimOptions.maxLen(maxLen).approximate());
        stringRedisTemplate.opsForStream().add(StreamRecords.string(fields).withStreamKey(key), options);
        if (ttl != null) {
            stringRedisTemplate.expire(key, ttl);
        }
    }

    @Override
    public List<Map<String, String>> streamRange(String key) {
        List<MapRecord<String, Object, Object>> records =
                stringRedisTemplate.opsForStream().range(key, Range.unbounded());
        if (records == null || records.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, String>> result = new ArrayList<>(records.size());
        for (MapRecord<String, Object, Object> record : records) {
            Map<Object, Object> raw = record.getValue();
            if (raw == null || raw.isEmpty()) {
                continue;
            }
            Map<String, String> entry = new LinkedHashMap<>(raw.size());
            for (Map.Entry<Object, Object> e : raw.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    entry.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
                }
            }
            result.add(entry);
        }
        return result;
    }
}
