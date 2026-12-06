package com.mcc.webagent.service.impl;

import com.mcc.webagent.cache.CacheService;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.config.WebAgentProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 轮次 SSE 事件流持久化存储（包级协作者）：
 * 封装单轮递增 {@code seq} 计数、通过 {@link CacheService} 执行 Redis Stream 写入/修剪/TTL 续期及断线重连游标回放。
 *
 * @author web-agent
 * @since 2026-12-06
 */
final class TurnEventStreamStore {

    private static final String FIELD_SEQ = "seq";
    private static final String FIELD_TYPE = "type";
    private static final String FIELD_PAYLOAD = "payload";

    private final WebAgentProperties properties;
    private final CacheService cacheService;
    private final Map<Long, AtomicInteger> seqCounters = new ConcurrentHashMap<>(32);

    TurnEventStreamStore(WebAgentProperties properties, CacheService cacheService) {
        this.properties = properties;
        this.cacheService = cacheService;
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

        cacheService.streamAdd(key, fields, maxLen, Duration.ofSeconds(ttlSeconds));
    }

    List<TurnEventFrame> readAfter(Long turnId, int afterSeq) {
        String key = RedisKeyConstant.buildTurnStreamKey(turnId);
        List<Map<String, String>> records = cacheService.streamRange(key);
        if (records == null || records.isEmpty()) {
            return Collections.emptyList();
        }
        List<TurnEventFrame> out = new ArrayList<>(records.size());
        for (Map<String, String> map : records) {
            String seqStr = map.get(FIELD_SEQ);
            String type = map.get(FIELD_TYPE);
            String payload = map.get(FIELD_PAYLOAD);
            if (seqStr == null || type == null) {
                continue;
            }
            try {
                int seq = Integer.parseInt(seqStr);
                if (seq > afterSeq) {
                    out.add(new TurnEventFrame(seq, type, payload != null ? payload : "{}"));
                }
            } catch (NumberFormatException ignored) {
                // 忽略异常格式的流条目
            }
        }
        return out;
    }
}
