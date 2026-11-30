package com.mcc.webagent.agent.event;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 对外标准 9 帧 SSE 协议的强类型载荷定义，统一收敛帧字段名，避免业务代码中散落无类型 Map 硬编码。
 *
 * @author mcc
 * @since 2026-12-01
 */
public final class SseFramePayloads {

    private SseFramePayloads() {
    }

    /**
     * 轮次开始帧载荷（{@code turn_start}）。
     */
    public record TurnStart(Long turnId, Long conversationId, String mode) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(4);
            map.put("turnId", turnId);
            map.put("conversationId", conversationId);
            map.put("mode", mode);
            return map;
        }
    }

    /**
     * 轮次结束帧载荷（{@code turn_end}）。
     */
    public record TurnEnd(Long messageId, String finishReason) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(4);
            map.put("messageId", messageId);
            map.put("finishReason", finishReason);
            return map;
        }
    }

    /**
     * 状态提示或文本/思考增量帧载荷（{@code status} / {@code thinking_delta} / {@code text_delta}）。
     */
    public record TextFrame(String source, String text) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(4);
            map.put("source", source);
            map.put("text", text);
            return map;
        }
    }

    /**
     * 工具调用开始帧载荷（{@code tool_start}）。
     */
    public record ToolStart(String source, String callId, String name, Map<String, Object> args) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(8);
            map.put("source", source);
            map.put("callId", callId);
            map.put("name", name);
            map.put("args", args != null ? args : Collections.emptyMap());
            return map;
        }
    }

    /**
     * 工具调用结果帧载荷（{@code tool_result}）。
     */
    public record ToolResult(
            String source,
            String callId,
            String status,
            String summary,
            String tail,
            Integer exitCode,
            long costMs) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(8);
            map.put("source", source);
            map.put("callId", callId);
            map.put("status", status);
            map.put("summary", summary);
            map.put("tail", tail);
            if (exitCode != null) {
                map.put("exitCode", exitCode);
            }
            map.put("costMs", costMs);
            return map;
        }
    }

    /**
     * 产物状态更新帧载荷（{@code artifact_update}）。
     */
    public record ArtifactUpdate(
            Long artifactId,
            String kind,
            String status,
            String title,
            Integer version,
            String previewUrl,
            String downloadUrl,
            Map<String, Object> meta) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(12);
            map.put("artifactId", artifactId);
            map.put("kind", kind);
            map.put("status", status);
            map.put("title", title);
            map.put("version", version);
            map.put("previewUrl", previewUrl);
            map.put("downloadUrl", downloadUrl);
            map.put("meta", meta != null ? meta : Collections.emptyMap());
            return map;
        }
    }
}
