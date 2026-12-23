package com.mcc.webagent.agent.telemetry;

import com.mcc.webagent.model.dto.ContextBreakdownDTO;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 单次模型请求的 3 项上下文构成不可变快照（严格对标 DSH：系统提示词 / 工具定义 / 对话消息）。
 *
 * @param systemTokens  系统提示词估算 Token
 * @param toolsTokens   工具定义 Schema 估算 Token
 * @param messageTokens 对话消息（含工具调用与返回、图片等非 SYSTEM 消息）估算 Token
 * @author web-agent
 * @since 2026-12-23
 */
public record ContextBreakdown(int systemTokens, int toolsTokens, int messageTokens) {

    public static final ContextBreakdown ZERO = new ContextBreakdown(0, 0, 0);

    public ContextBreakdown {
        systemTokens = Math.max(0, systemTokens);
        toolsTokens = Math.max(0, toolsTokens);
        messageTokens = Math.max(0, messageTokens);
    }

    public int total() {
        return systemTokens + toolsTokens + messageTokens;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>(4);
        map.put("systemTokens", systemTokens);
        map.put("toolsTokens", toolsTokens);
        map.put("messageTokens", messageTokens);
        return map;
    }

    public ContextBreakdownDTO toDto() {
        return new ContextBreakdownDTO(systemTokens, toolsTokens, messageTokens);
    }

    public static ContextBreakdown fromMap(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            return null;
        }
        int sys = readNonNegativeInt(map.get("systemTokens"));
        int tools = readNonNegativeInt(map.get("toolsTokens"));
        int msgs = readNonNegativeInt(map.get("messageTokens"));
        if (sys == 0 && tools == 0 && msgs == 0) {
            return null;
        }
        return new ContextBreakdown(sys, tools, msgs);
    }

    private static int readNonNegativeInt(Object value) {
        if (value instanceof Number n) {
            return Math.max(0, n.intValue());
        }
        if (value instanceof String s && !s.isBlank()) {
            try {
                return Math.max(0, Integer.parseInt(s.trim()));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }
}
