package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.config.WebAgentProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 轮次 SSE 事件流持久化存储（包级协作者）：
 * 封装单轮递增 {@code seq} 计数、Redis Stream 写入/修剪/TTL 续期、断线重连游标回放与无 Redis 内存降级。
 *
 * @author web-agent
 * @since 2026-12-06
 */
final class TurnEventStreamStore {

    private static final String FIELD_SEQ = "seq";
    private static final String FIELD_TYPE = "type";
    private static final String FIELD_PAYLOAD = "payload";

    private final WebAgentProperties properties;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final Map<Long, AtomicInteger> seqCounters = new ConcurrentHashMap<>(32);
    private final Map<Long, List<TurnEventFrame>> inMemoryFallback = new ConcurrentHashMap<>(16);

    TurnEventStreamStore(
            WebAgentProperties properties,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider) {
        this.properties = properties;
        this.redisTemplateProvider = redisTemplateProvider;
    }

    int nextSeq(Long turnId) {
        return seqCounters.computeIfAbsent(turnId, id -> new AtomicInteger(0)).incrementAndGet();
    }

    int currentSeq(Long turnId) {
        AtomicInteger counter = seqCounters.get(turnId);
        return counter != null ? counter.get() : 0;
    }

    void clearCounter(Long turnId) {
        seqCounters.remove(turnId);
    }

    void append(Long turnId, TurnEventFrame frame) {
        StringRedisTemplate redisTemplate = resolveRedisTemplate();
        if (redisTemplate == null) {
            inMemoryFallback.computeIfAbsent(turnId, k -> new CopyOnWriteArrayList<>()).add(frame);
            return;
        }
        String key = RedisKeyConstant.buildTurnStreamKey(turnId);
        Map<String, String> fields = new LinkedHashMap<>(4);
        fields.put(FIELD_SEQ, String.valueOf(frame.seq()));
        fields.put(FIELD_TYPE, frame.type());
        fields.put(FIELD_PAYLOAD, frame.payloadJson());

        WebAgentProperties.Turn turnProps = properties.getTurn();
        long maxLen = turnProps.getStreamMaxLen() > 0 ? turnProps.getStreamMaxLen() : ChatConstant.DEFAULT_STREAM_MAX_LEN;
        long ttlSeconds = turnProps.getStreamTtlSeconds() > 0
                ? turnProps.getStreamTtlSeconds()
                : ChatConstant.DEFAULT_STREAM_TTL_SECONDS;

        redisTemplate.opsForStream().add(
                StreamRecords.string(fields).withStreamKey(key),
                RedisStreamCommands.XAddOptions.trim(
                        RedisStreamCommands.TrimOptions.maxLen(maxLen).approximate()));
        redisTemplate.expire(key, Duration.ofSeconds(ttlSeconds));
    }

    List<TurnEventFrame> readAfter(Long turnId, int afterSeq) {
        StringRedisTemplate redisTemplate = resolveRedisTemplate();
        if (redisTemplate == null) {
            return inMemoryFallback.getOrDefault(turnId, Collections.emptyList()).stream()
                    .filter(f -> f.seq() > afterSeq)
                    .toList();
        }
        String key = RedisKeyConstant.buildTurnStreamKey(turnId);
        List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream().range(key, Range.unbounded());
        if (records == null || records.isEmpty()) {
            return Collections.emptyList();
        }
        List<TurnEventFrame> out = new ArrayList<>(records.size());
        for (MapRecord<String, Object, Object> rec : records) {
            Map<Object, Object> map = rec.getValue();
            Object seqObj = map.get(FIELD_SEQ);
            Object typeObj = map.get(FIELD_TYPE);
            Object payloadObj = map.get(FIELD_PAYLOAD);
            if (seqObj == null || typeObj == null) {
                continue;
            }
            try {
                int seq = Integer.parseInt(String.valueOf(seqObj));
                if (seq > afterSeq) {
                    out.add(new TurnEventFrame(
                            seq,
                            String.valueOf(typeObj),
                            payloadObj != null ? String.valueOf(payloadObj) : "{}"));
                }
            } catch (NumberFormatException ignored) {
                // 忽略异常格式的流条目
            }
        }
        return out;
    }

    private StringRedisTemplate resolveRedisTemplate() {
        return redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null;
    }
}
