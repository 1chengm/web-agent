package com.mcc.webagent.agent.event;

import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.enums.ToolCallStatusEnum;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 轮次结构化消息块归约器：负责将流式事件高效归约为 {@code chat_message.blocks} 持久化结构及正文摘要。
 * <p>
 * 内部对连续思考/文本块使用 {@link StringBuilder} 原地追加，避免逐 Token 拼接产生 O(N^2) 字符串拷贝，
 * 仅在 {@link #snapshotBlocks()} 落库时物化为标准 JSON 兼容 Map 列表。
 *
 * @author mcc
 * @since 2026-12-01
 */
final class MessageBlockAccumulator {

    private static final int PREVIEW_BUFFER_CAP = 400;

    private final Object lock = new Object();
    private final List<BlockEntry> entries = new ArrayList<>(16);
    private final Map<String, ToolCallEntry> toolCallEntries = new HashMap<>(16);
    private final StringBuilder mainTextPreview = new StringBuilder();

    private sealed interface BlockEntry permits StatusEntry, TextEntry, ToolCallEntry, ToolResultEntry, ArtifactEntry {
        Map<String, Object> toMap();
    }

    private record StatusEntry(String source, String text) implements BlockEntry {
        @Override
        public Map<String, Object> toMap() {
            Map<String, Object> block = new LinkedHashMap<>(4);
            block.put("type", MessageBlockTypeEnum.STATUS.getCode());
            block.put("source", source);
            block.put("text", text);
            return block;
        }
    }

    private static final class TextEntry implements BlockEntry {
        final MessageBlockTypeEnum type;
        final String source;
        final StringBuilder text = new StringBuilder();

        TextEntry(MessageBlockTypeEnum type, String source, String initial) {
            this.type = type;
            this.source = source;
            this.text.append(initial);
        }

        @Override
        public Map<String, Object> toMap() {
            Map<String, Object> block = new LinkedHashMap<>(4);
            block.put("type", type.getCode());
            block.put("source", source);
            block.put("text", text.toString());
            return block;
        }
    }

    private static final class ToolCallEntry implements BlockEntry {
        final String source;
        final String callId;
        final String name;
        final Map<String, Object> args;
        String status = ToolCallStatusEnum.RUNNING.getWireCode();
        String summary;
        String tail;
        Integer exitCode;
        Long costMs;

        ToolCallEntry(String source, String callId, String name, Map<String, Object> args) {
            this.source = source;
            this.callId = callId;
            this.name = name;
            this.args = args != null ? new LinkedHashMap<>(args) : Collections.emptyMap();
        }

        void complete(ToolCallStatusEnum finalStatus, String summary, String tail, Integer exitCode, long costMs) {
            this.status = finalStatus.getWireCode();
            this.summary = summary;
            this.tail = tail;
            this.exitCode = exitCode;
            this.costMs = costMs;
        }

        @Override
        public Map<String, Object> toMap() {
            Map<String, Object> block = new LinkedHashMap<>(12);
            block.put("type", MessageBlockTypeEnum.TOOL_CALL.getCode());
            block.put("source", source);
            block.put("callId", callId);
            block.put("name", name);
            block.put("args", args);
            block.put("status", status);
            if (summary != null) {
                block.put("summary", summary);
            }
            if (tail != null) {
                block.put("tail", tail);
            }
            if (exitCode != null) {
                block.put("exitCode", exitCode);
            }
            if (costMs != null) {
                block.put("costMs", costMs);
            }
            return block;
        }
    }

    private record ToolResultEntry(
            String source,
            String callId,
            String status,
            String summary,
            String tail,
            Integer exitCode,
            long costMs) implements BlockEntry {
        @Override
        public Map<String, Object> toMap() {
            Map<String, Object> block = new LinkedHashMap<>(8);
            block.put("type", MessageBlockTypeEnum.TOOL_RESULT.getCode());
            block.put("source", source);
            block.put("callId", callId);
            block.put("status", status);
            block.put("summary", summary);
            block.put("tail", tail);
            if (exitCode != null) {
                block.put("exitCode", exitCode);
            }
            block.put("costMs", costMs);
            return block;
        }
    }

    private record ArtifactEntry(
            Long artifactId,
            String kind,
            String status,
            String title,
            Long siteId,
            Integer version,
            String previewUrl,
            String downloadUrl,
            Map<String, Object> meta) implements BlockEntry {
        @Override
        public Map<String, Object> toMap() {
            Map<String, Object> block = new LinkedHashMap<>(16);
            block.put("type", MessageBlockTypeEnum.ARTIFACT.getCode());
            block.put("artifactId", artifactId);
            block.put("kind", kind);
            block.put("status", status);
            block.put("title", title);
            block.put("siteId", siteId);
            block.put("version", version);
            block.put("previewUrl", previewUrl);
            block.put("downloadUrl", downloadUrl);
            block.put("meta", meta);
            return block;
        }
    }

    /**
     * 追加状态提示块。
     */
    void appendStatus(String source, String text) {
        synchronized (lock) {
            entries.add(new StatusEntry(source, text));
        }
    }

    /**
     * 追加并合并同类型、同来源的连续思考/正文增量块。
     */
    void appendTextDelta(MessageBlockTypeEnum type, String source, String delta) {
        synchronized (lock) {
            if (!entries.isEmpty() && entries.get(entries.size() - 1) instanceof TextEntry last
                    && last.type == type
                    && source.equals(last.source)) {
                last.text.append(delta);
            } else {
                entries.add(new TextEntry(type, source, delta));
            }
            if (type == MessageBlockTypeEnum.TEXT
                    && EventSourceEnum.MAIN.matches(source)
                    && mainTextPreview.length() < PREVIEW_BUFFER_CAP) {
                mainTextPreview.append(delta);
            }
        }
    }

    /**
     * 追加运行中的工具调用卡片块。
     */
    void appendToolCall(String source, String callId, String name, Map<String, Object> args) {
        synchronized (lock) {
            ToolCallEntry entry = new ToolCallEntry(source, callId, name, args);
            entries.add(entry);
            toolCallEntries.put(callId, entry);
        }
    }

    /**
     * 将工具执行结果回填至对应工具卡片；若无前置卡片则补录独立结果块。
     */
    void completeToolCall(
            String source,
            String callId,
            ToolCallStatusEnum status,
            String summary,
            String tail,
            Integer exitCode,
            long costMs) {
        synchronized (lock) {
            ToolCallEntry existing = toolCallEntries.remove(callId);
            if (existing != null) {
                existing.complete(status, summary, tail, exitCode, costMs);
                return;
            }
            entries.add(new ToolResultEntry(
                    source, callId, status.getWireCode(), summary, tail, exitCode, costMs));
        }
    }

    /**
     * 写入或按 {@code artifactId} 原地更新产物卡片块。
     */
    void upsertArtifact(
            Long artifactId,
            ArtifactKindEnum kind,
            ArtifactStatusEnum status,
            String title,
            Long siteId,
            Integer version,
            String previewUrl,
            String downloadUrl,
            Map<String, Object> safeMeta) {
        ArtifactEntry entry = new ArtifactEntry(
                artifactId,
                kind.getCode(),
                status.getStreamCode(),
                title,
                siteId,
                version,
                previewUrl,
                downloadUrl,
                new LinkedHashMap<>(safeMeta));
        synchronized (lock) {
            if (artifactId != null) {
                for (int i = 0; i < entries.size(); i++) {
                    if (entries.get(i) instanceof ArtifactEntry existing
                            && artifactId.equals(existing.artifactId())) {
                        entries.set(i, entry);
                        return;
                    }
                }
            }
            entries.add(entry);
        }
    }

    /**
     * 物化当前时刻的结构化消息块快照，供终态持久化。
     */
    List<Map<String, Object>> snapshotBlocks() {
        synchronized (lock) {
            List<Map<String, Object>> snapshot = new ArrayList<>(entries.size());
            for (BlockEntry entry : entries) {
                snapshot.add(entry.toMap());
            }
            return snapshot;
        }
    }

    /**
     * 返回主通道正文截断摘要。
     */
    String textPreview() {
        String preview;
        synchronized (lock) {
            preview = mainTextPreview.toString().trim();
        }
        if (preview.length() > ChatConstant.MAX_TEXT_PREVIEW_LENGTH) {
            return preview.substring(0, ChatConstant.MAX_TEXT_PREVIEW_LENGTH);
        }
        return preview;
    }
}
