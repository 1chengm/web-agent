package com.mcc.webagent.agent.event;

import com.mcc.webagent.common.enums.ModelSlotEnum;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 线程安全的按模型槽位拆分统计 Token 消耗累加器。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public class UsageAccumulator {

    /**
     * 单个模型槽位的输入/输出 Token 原子计数器。
     */
    public static final class SlotCounter {

        private final AtomicInteger prompt = new AtomicInteger(0);
        private final AtomicInteger completion = new AtomicInteger(0);

        /**
         * 累加输入与输出 Token 数量。
         */
        public void add(int inputTokens, int outputTokens) {
            if (inputTokens > 0) {
                prompt.addAndGet(inputTokens);
            }
            if (outputTokens > 0) {
                completion.addAndGet(outputTokens);
            }
        }

        public int prompt() {
            return prompt.get();
        }

        public int completion() {
            return completion.get();
        }
    }

    private final Map<String, SlotCounter> slots = new ConcurrentHashMap<>(8);

    /**
     * 按模型槽位枚举累加 Token 消耗。
     */
    public void add(ModelSlotEnum slot, int inputTokens, int outputTokens) {
        add(slot != null ? slot.getCode() : ModelSlotEnum.CHAT.getCode(), inputTokens, outputTokens);
    }

    /**
     * 按槽位名称累加 Token 消耗。
     */
    public void add(String slot, int inputTokens, int outputTokens) {
        String key = (slot == null || slot.isBlank()) ? ModelSlotEnum.CHAT.getCode() : slot;
        slots.computeIfAbsent(key, k -> new SlotCounter()).add(inputTokens, outputTokens);
    }

    /**
     * 汇总所有槽位的输入 Token 总量。
     */
    public int totalPromptTokens() {
        return slots.values().stream().mapToInt(SlotCounter::prompt).sum();
    }

    /**
     * 汇总所有槽位的输出 Token 总量。
     */
    public int totalCompletionTokens() {
        return slots.values().stream().mapToInt(SlotCounter::completion).sum();
    }

    /**
     * 生成按槽位键排序的用量明细映射表，用于数据库 JSONB 持久化与 SSE 输出。
     */
    public Map<String, Object> detailMap() {
        Map<String, Object> detail = new LinkedHashMap<>(8);
        slots.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> {
                    Map<String, Object> item = new LinkedHashMap<>(4);
                    item.put("prompt", entry.getValue().prompt());
                    item.put("completion", entry.getValue().completion());
                    detail.put(entry.getKey(), item);
                });
        return detail;
    }

    /**
     * 组装标准 SSE {@code usage} 帧载荷。
     *
     * @param elapsedMs 本轮总耗时（毫秒）
     * @return SSE usage 帧数据映射表
     */
    public Map<String, Object> toUsageFrameData(long elapsedMs) {
        Map<String, Object> data = new LinkedHashMap<>(8);
        data.put("promptTokens", totalPromptTokens());
        data.put("completionTokens", totalCompletionTokens());
        data.put("elapsedMs", Math.max(0L, elapsedMs));
        data.put("detail", detailMap());
        return data;
    }
}
