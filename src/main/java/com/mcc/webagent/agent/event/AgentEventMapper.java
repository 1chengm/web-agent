package com.mcc.webagent.agent.event;

import com.fasterxml.jackson.databind.JsonNode;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.agent.telemetry.TurnTelemetryProjection;
import com.mcc.webagent.agent.tool.RenderInteractiveWidgetTool;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.common.enums.ToolCallStatusEnum;
import com.mcc.webagent.common.util.JsonUtils;
import com.mcc.webagent.common.util.ToolOutputParser;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ToolCallDeltaEvent;
import io.agentscope.core.event.ToolCallEndEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultStartEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 单轮 AgentScope 内部事件映射器：将 {@link AgentEvent} 转换为前端 SSE 帧，
 * 并同步维护本轮持久化消息块、工具调用审计与遥测状态。
 *
 * @author mcc
 * @since 2026-11-24
 */
public class AgentEventMapper {

    private static final int MAX_TOOL_OUTPUT_CHARS = 65_536;
    private static final int TAIL_MAX_LINES = 50;
    private static final int TAIL_MAX_CHARS = 2_000;
    private static final int SUMMARY_MAX_CHARS = 240;
    private static final int PREVIEW_BUFFER_CAP = 400;
    private static final long WIDGET_EMIT_INTERVAL_MS = 120L;
    private static final int WIDGET_MIN_DELTA_CHARS = 64;
    private static final int WIDGET_MAX_RAW_CHARS = 131_072;

    private final Long turnId;
    private final TurnEventPublisher publisher;
    private final ToolAuditCallback auditCallback;
    private final long turnStartMs;
    private final Clock clock;
    @Getter
    private final TurnTelemetryProjection telemetry;
    @Setter
    private volatile Runnable stepGuard;

    private final Map<String, PendingTool> pendingTools = new ConcurrentHashMap<>(8);
    private final Map<String, Boolean> textDeltaSeenBySource = new ConcurrentHashMap<>(4);
    private final List<Map<String, Object>> blocks = new ArrayList<>(16);
    private final Map<String, Map<String, Object>> toolBlocks = new HashMap<>(8);
    private final StringBuilder textPreviewBuf = new StringBuilder();
    private Map<String, Object> activeTextBlock;
    private StringBuilder activeTextBuf;

    private final StringBuilder widgetArgsBuf = new StringBuilder();
    private String widgetCallId;
    private long widgetArtifactId;
    private String lastWidgetTitle = "";
    private int lastWidgetCodeLen = -1;
    private long lastWidgetEmitMs;

    public AgentEventMapper(Long turnId, TurnEventPublisher publisher, ToolAuditCallback auditCallback) {
        this(turnId, publisher, auditCallback, ModelFactory.DEFAULT_CONTEXT_WINDOW, System.currentTimeMillis(), Clock.systemUTC());
    }

    public AgentEventMapper(
            Long turnId,
            TurnEventPublisher publisher,
            ToolAuditCallback auditCallback,
            int defaultContextWindow,
            long turnStartMs,
            Clock clock) {
        this.turnId = turnId;
        this.publisher = publisher;
        this.auditCallback = auditCallback;
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.turnStartMs = turnStartMs > 0L ? turnStartMs : this.clock.millis();
        this.telemetry = new TurnTelemetryProjection(defaultContextWindow, this.clock);
    }

    /**
     * 消费单条 AgentScope 事件并分发至遥测、消息块与 SSE 推送。
     */
    public void handleAgentEvent(AgentEvent event, EventSourceEnum defaultSource) {
        if (event == null) {
            return;
        }
        boolean telemetryUpdated = telemetry.apply(event);
        String source = resolveSource(event.getSource(), defaultSource.getCode());
        switch (event.getType()) {
            case THINKING_BLOCK_DELTA -> {
                if (event instanceof ThinkingBlockDeltaEvent te && te.getDelta() != null && !te.getDelta().isEmpty()) {
                    publisher.publish(turnId, SseEventTypeEnum.THINKING_DELTA, new SseFramePayloads.TextFrame(source, te.getDelta()));
                    appendTextBlock(MessageBlockTypeEnum.THINKING, source, te.getDelta());
                }
            }
            case TEXT_BLOCK_DELTA -> {
                if (event instanceof TextBlockDeltaEvent te && te.getDelta() != null && !te.getDelta().isEmpty()) {
                    textDeltaSeenBySource.put(source, Boolean.TRUE);
                    emitTextDelta(source, te.getDelta());
                }
            }
            case TOOL_CALL_START -> {
                if (event instanceof ToolCallStartEvent tc) {
                    pendingTools.computeIfAbsent(
                            normalizeCallId(tc.getToolCallId()),
                            id -> new PendingTool(source, id, safeToolName(tc.getToolCallName())));
                    if (RenderInteractiveWidgetTool.TOOL_NAME.equals(tc.getToolCallName())) {
                        beginWidgetStream(tc.getToolCallId());
                    }
                }
            }
            case TOOL_CALL_DELTA -> handleToolCallDelta(event);
            case TOOL_CALL_END -> {
                if (event instanceof ToolCallEndEvent te) {
                    emitToolStartIfAbsent(source, te.getToolCallId(), te.getToolCallName(), null);
                    flushWidgetStream(te.getToolCallId());
                }
            }
            case TOOL_RESULT_START -> {
                if (event instanceof ToolResultStartEvent trs) {
                    PendingTool pending = pendingTools.computeIfAbsent(
                            normalizeCallId(trs.getToolCallId()),
                            id -> new PendingTool(source, id, safeToolName(trs.getToolCallName())));
                    synchronized (pending) {
                        pending.execStartMs = TurnTelemetryProjection.parseEventTimeMs(trs.getCreatedAt(), clock);
                    }
                }
            }
            case TOOL_RESULT_TEXT_DELTA -> {
                if (event instanceof ToolResultTextDeltaEvent trd && trd.getDelta() != null && !trd.getDelta().isEmpty()) {
                    PendingTool pending = pendingTools.computeIfAbsent(
                            normalizeCallId(trd.getToolCallId()),
                            id -> new PendingTool(source, id, safeToolName(trd.getToolCallName())));
                    synchronized (pending) {
                        pending.totalOutputChars += trd.getDelta().length();
                        if (pending.outputBuf.length() < MAX_TOOL_OUTPUT_CHARS) {
                            pending.outputBuf.append(trd.getDelta());
                        }
                    }
                }
            }
            case TOOL_RESULT_END -> handleToolResultEnd(event, source);
            case AGENT_RESULT -> {
                if (event instanceof AgentResultEvent are
                        && EventSourceEnum.MAIN.matches(source)
                        && !Boolean.TRUE.equals(textDeltaSeenBySource.get(source))
                        && are.getResult() != null) {
                    String text = are.getResult().getTextContent();
                    if (text != null && !text.isBlank()) {
                        textDeltaSeenBySource.put(source, Boolean.TRUE);
                        emitTextDelta(source, text);
                    }
                }
            }
            default -> {
                // 其他生命周期事件已由遥测状态机处理
            }
        }
        if (telemetryUpdated) {
            emitUsageSnapshot();
        }
    }

    /**
     * 推送当前轮次实时 {@code usage} 帧并触发步级护栏回调。
     */
    public void emitUsageSnapshot() {
        if (telemetry.isClosed()) {
            return;
        }
        long elapsedMs = Math.max(0L, clock.millis() - turnStartMs);
        publisher.publish(turnId, SseEventTypeEnum.USAGE, telemetry.toUsageFrameData(elapsedMs));
        Runnable guard = this.stepGuard;
        if (guard != null) {
            guard.run();
        }
    }

    /**
     * 发送状态提示帧并记录至消息块。
     */
    public void emitStatus(EventSourceEnum source, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        String src = source != null ? source.getCode() : EventSourceEnum.MAIN.getCode();
        publisher.publish(turnId, SseEventTypeEnum.STATUS, new SseFramePayloads.TextFrame(src, text));
        synchronized (blocks) {
            flushActiveTextLocked();
            Map<String, Object> block = new LinkedHashMap<>(4);
            block.put("type", MessageBlockTypeEnum.STATUS.getCode());
            block.put("source", src);
            block.put("text", text);
            blocks.add(block);
        }
    }

    /**
     * 发送正文增量帧并合并至连续文本块。
     */
    public void emitTextDelta(String source, String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        String src = resolveSource(source, EventSourceEnum.MAIN.getCode());
        publisher.publish(turnId, SseEventTypeEnum.TEXT_DELTA, new SseFramePayloads.TextFrame(src, delta));
        appendTextBlock(MessageBlockTypeEnum.TEXT, src, delta);
    }

    /**
     * 记录前置中间件捕获的工具入参并确保发送 {@code tool_start} 帧。
     */
    public void registerToolArgs(EventSourceEnum source, String callId, String toolName, Map<String, Object> args) {
        String src = source != null ? source.getCode() : EventSourceEnum.MAIN.getCode();
        String id = normalizeCallId(callId);
        PendingTool pending = pendingTools.computeIfAbsent(id, k -> new PendingTool(src, k, safeToolName(toolName)));
        Map<String, Object> safeArgs = copyArgs(args);
        boolean emitNow;
        synchronized (pending) {
            pending.args = safeArgs;
            if (pending.execStartMs < 0L) {
                pending.execStartMs = clock.millis();
            }
            emitNow = !pending.startEmitted;
            pending.startEmitted = true;
        }
        if (emitNow) {
            publishToolStart(pending.source, id, pending.name, safeArgs);
        }
    }

    /**
     * 发送产物更新帧并在终态或大纲阶段写入消息块。
     */
    public void emitArtifactUpdate(
            Long artifactId,
            ArtifactKindEnum kind,
            ArtifactStatusEnum status,
            String title,
            Long siteId,
            Integer version,
            String previewUrl,
            String downloadUrl,
            Map<String, Object> meta) {

        Map<String, Object> safeMeta = new LinkedHashMap<>(8);
        if (meta != null) {
            safeMeta.putAll(meta);
        }
        if (siteId != null && !safeMeta.containsKey("siteId")) {
            safeMeta.put("siteId", siteId);
        }

        publisher.publish(
                turnId,
                SseEventTypeEnum.ARTIFACT_UPDATE,
                new SseFramePayloads.ArtifactUpdate(
                        artifactId, kind.getCode(), status.getStreamCode(), title, version, previewUrl, downloadUrl, safeMeta));

        if (status.isTerminal() || "outline".equals(safeMeta.get("stage"))) {
            upsertArtifactBlock(artifactId, kind, status, title, siteId, version, previewUrl, downloadUrl, safeMeta);
        }
    }

    /**
     * 复用当前流式交互组件已分配的 {@code artifactId}，未命中时生成新 ID。
     */
    public synchronized long claimWidgetArtifactId(String callId) {
        if (widgetArtifactId > 0L && (callId == null || callId.isBlank() || callId.equals(widgetCallId))) {
            long id = widgetArtifactId;
            widgetCallId = null;
            widgetArtifactId = 0L;
            widgetArgsBuf.setLength(0);
            lastWidgetTitle = "";
            lastWidgetCodeLen = -1;
            lastWidgetEmitMs = 0L;
            return id;
        }
        return RenderInteractiveWidgetTool.nextWidgetArtifactId();
    }

    /**
     * 返回当前已归约的结构化消息块快照，供终态落库。
     */
    public List<Map<String, Object>> snapshotBlocks() {
        synchronized (blocks) {
            flushActiveTextLocked();
            List<Map<String, Object>> copy = new ArrayList<>(blocks.size());
            for (Map<String, Object> block : blocks) {
                copy.add(new LinkedHashMap<>(block));
            }
            return copy;
        }
    }

    /**
     * 返回主通道正文截断摘要。
     */
    public String getTextPreview() {
        String preview;
        synchronized (blocks) {
            preview = textPreviewBuf.toString().trim();
        }
        return preview.length() > ChatConstant.MAX_TEXT_PREVIEW_LENGTH
                ? preview.substring(0, ChatConstant.MAX_TEXT_PREVIEW_LENGTH)
                : preview;
    }

    private void emitToolStartIfAbsent(String source, String callId, String toolName, Map<String, Object> fallbackArgs) {
        String id = normalizeCallId(callId);
        PendingTool pending = pendingTools.computeIfAbsent(id, k -> new PendingTool(source, k, safeToolName(toolName)));
        Map<String, Object> resolvedArgs;
        synchronized (pending) {
            if (pending.startEmitted) {
                return;
            }
            if (pending.args == null) {
                pending.args = copyArgs(fallbackArgs);
            }
            pending.startEmitted = true;
            resolvedArgs = pending.args;
        }
        publishToolStart(pending.source, id, pending.name, resolvedArgs);
    }

    private void publishToolStart(String source, String callId, String name, Map<String, Object> args) {
        String src = resolveSource(source, EventSourceEnum.MAIN.getCode());
        Map<String, Object> safeArgs = args != null ? args : Collections.emptyMap();
        publisher.publish(turnId, SseEventTypeEnum.TOOL_START, new SseFramePayloads.ToolStart(src, callId, name, safeArgs));

        synchronized (blocks) {
            flushActiveTextLocked();
            Map<String, Object> block = new LinkedHashMap<>(12);
            block.put("type", MessageBlockTypeEnum.TOOL_CALL.getCode());
            block.put("source", src);
            block.put("callId", callId);
            block.put("name", name);
            block.put("args", new LinkedHashMap<>(safeArgs));
            block.put("status", ToolCallStatusEnum.RUNNING.getWireCode());
            blocks.add(block);
            toolBlocks.put(callId, block);
        }
    }

    private void handleToolResultEnd(AgentEvent event, String source) {
        if (!(event instanceof ToolResultEndEvent tre)) {
            return;
        }
        ToolCallStatusEnum status = ToolCallStatusEnum.fromAgentScopeState(tre.getState());
        long endMs = TurnTelemetryProjection.parseEventTimeMs(tre.getCreatedAt(), clock);
        String id = normalizeCallId(tre.getToolCallId());
        PendingTool pending = pendingTools.remove(id);

        String toolSource = pending != null ? pending.source : source;
        String toolName = pending != null ? pending.name : safeToolName(tre.getToolCallName());
        Map<String, Object> args = Collections.emptyMap();
        String rawOutput = "";
        int outputChars = 0;
        long costMs = 0L;
        boolean needStart = true;

        if (pending != null) {
            synchronized (pending) {
                needStart = !pending.startEmitted;
                pending.startEmitted = true;
                args = pending.args != null ? pending.args : Collections.emptyMap();
                rawOutput = pending.outputBuf.toString();
                outputChars = Math.max(pending.totalOutputChars, rawOutput.length());
                costMs = pending.execStartMs > 0L ? Math.max(0L, endMs - pending.execStartMs) : 0L;
            }
        }

        if (needStart) {
            publishToolStart(toolSource, id, toolName, args);
        }

        String src = resolveSource(toolSource, EventSourceEnum.MAIN.getCode());
        String summary = buildSummary(rawOutput, status);
        String tail = buildTail(rawOutput);
        Integer exitCode = ToolOutputParser.extractExecuteExitCode(toolName, rawOutput);

        publisher.publish(
                turnId,
                SseEventTypeEnum.TOOL_RESULT,
                new SseFramePayloads.ToolResult(src, id, status.getWireCode(), summary, tail, exitCode, costMs));

        synchronized (blocks) {
            flushActiveTextLocked();
            Map<String, Object> target = toolBlocks.remove(id);
            if (target != null) {
                target.put("status", status.getWireCode());
                target.put("summary", summary);
                target.put("tail", tail);
                if (exitCode != null) {
                    target.put("exitCode", exitCode);
                }
                target.put("costMs", costMs);
            } else {
                Map<String, Object> block = new LinkedHashMap<>(8);
                block.put("type", MessageBlockTypeEnum.TOOL_RESULT.getCode());
                block.put("source", src);
                block.put("callId", id);
                block.put("status", status.getWireCode());
                block.put("summary", summary);
                block.put("tail", tail);
                if (exitCode != null) {
                    block.put("exitCode", exitCode);
                }
                block.put("costMs", costMs);
                blocks.add(block);
            }
        }

        if (auditCallback != null) {
            String errMsg = status == ToolCallStatusEnum.SUCCESS ? null : summary;
            auditCallback.record(src, id, toolName, args, status, outputChars, outputChars > TAIL_MAX_CHARS, exitCode, costMs, errMsg);
        }
    }

    private void appendTextBlock(MessageBlockTypeEnum type, String source, String delta) {
        synchronized (blocks) {
            if (activeTextBlock != null
                    && type.getCode().equals(activeTextBlock.get("type"))
                    && source.equals(activeTextBlock.get("source"))) {
                activeTextBuf.append(delta);
            } else {
                flushActiveTextLocked();
                Map<String, Object> block = new LinkedHashMap<>(4);
                block.put("type", type.getCode());
                block.put("source", source);
                block.put("text", delta);
                blocks.add(block);
                activeTextBlock = block;
                activeTextBuf = new StringBuilder(delta);
            }
            if (type == MessageBlockTypeEnum.TEXT
                    && EventSourceEnum.MAIN.matches(source)
                    && textPreviewBuf.length() < PREVIEW_BUFFER_CAP) {
                textPreviewBuf.append(delta);
            }
        }
    }

    private void flushActiveTextLocked() {
        if (activeTextBlock != null && activeTextBuf != null) {
            activeTextBlock.put("text", activeTextBuf.toString());
            activeTextBlock = null;
            activeTextBuf = null;
        }
    }

    private void upsertArtifactBlock(
            Long artifactId,
            ArtifactKindEnum kind,
            ArtifactStatusEnum status,
            String title,
            Long siteId,
            Integer version,
            String previewUrl,
            String downloadUrl,
            Map<String, Object> safeMeta) {
        Map<String, Object> block = new LinkedHashMap<>(16);
        block.put("type", MessageBlockTypeEnum.ARTIFACT.getCode());
        block.put("artifactId", artifactId);
        block.put("kind", kind.getCode());
        block.put("status", status.getStreamCode());
        block.put("title", title);
        block.put("siteId", siteId);
        block.put("version", version);
        block.put("previewUrl", previewUrl);
        block.put("downloadUrl", downloadUrl);
        block.put("meta", new LinkedHashMap<>(safeMeta));

        synchronized (blocks) {
            flushActiveTextLocked();
            if (artifactId != null) {
                for (int i = 0; i < blocks.size(); i++) {
                    Map<String, Object> existing = blocks.get(i);
                    if (MessageBlockTypeEnum.ARTIFACT.matches(existing.get("type"))
                            && artifactId.equals(existing.get("artifactId"))) {
                        blocks.set(i, block);
                        return;
                    }
                }
            }
            blocks.add(block);
        }
    }

    private synchronized void beginWidgetStream(String callId) {
        widgetCallId = callId;
        widgetArtifactId = RenderInteractiveWidgetTool.nextWidgetArtifactId();
        widgetArgsBuf.setLength(0);
        lastWidgetTitle = "";
        lastWidgetCodeLen = -1;
        lastWidgetEmitMs = clock.millis();
        emitArtifactUpdate(
                widgetArtifactId, ArtifactKindEnum.INLINE_WIDGET, ArtifactStatusEnum.GENERATING,
                "", null, null, null, null, Map.of("stage", "streaming", "code", "", "chars", 0));
    }

    private synchronized void handleToolCallDelta(AgentEvent event) {
        if (!(event instanceof ToolCallDeltaEvent td) || td.getDelta() == null || td.getDelta().isEmpty()) {
            return;
        }
        if (widgetArtifactId == 0L) {
            if (!RenderInteractiveWidgetTool.TOOL_NAME.equals(td.getToolCallName())) {
                return;
            }
            beginWidgetStream(td.getToolCallId());
        } else if (td.getToolCallId() != null && !td.getToolCallId().isBlank() && !td.getToolCallId().equals(widgetCallId)) {
            return;
        }
        int remaining = WIDGET_MAX_RAW_CHARS - widgetArgsBuf.length();
        if (remaining > 0) {
            String delta = td.getDelta();
            widgetArgsBuf.append(delta.length() <= remaining ? delta : delta.substring(0, remaining));
        }
        emitWidgetStreamIfNeeded(false);
    }

    private synchronized void flushWidgetStream(String callId) {
        if (widgetArtifactId > 0L && (callId == null || callId.isBlank() || callId.equals(widgetCallId))) {
            emitWidgetStreamIfNeeded(true);
        }
    }

    private void emitWidgetStreamIfNeeded(boolean force) {
        JsonNode node = JsonUtils.readPartialObject(widgetArgsBuf.toString());
        if (node == null) {
            return;
        }
        String title = node.path("title").asText("");
        String code = node.path("code").asText("");
        int heightHint = node.path("heightHint").asInt(0);
        long now = clock.millis();

        boolean titleChanged = !title.isEmpty() && !title.equals(lastWidgetTitle);
        boolean shouldEmit = (lastWidgetCodeLen < 0 && (!code.isEmpty() || !title.isEmpty()))
                || titleChanged
                || (code.length() - lastWidgetCodeLen >= WIDGET_MIN_DELTA_CHARS
                        && now - lastWidgetEmitMs >= WIDGET_EMIT_INTERVAL_MS)
                || (force && code.length() > lastWidgetCodeLen);
        if (!shouldEmit) {
            return;
        }

        lastWidgetEmitMs = now;
        lastWidgetCodeLen = code.length();
        if (!title.isEmpty()) {
            lastWidgetTitle = title;
        }

        Map<String, Object> meta = new LinkedHashMap<>(6);
        meta.put("stage", "streaming");
        meta.put("code", code);
        meta.put("chars", code.length());
        if (heightHint > 0) {
            meta.put("heightHint", heightHint);
        }
        emitArtifactUpdate(
                widgetArtifactId, ArtifactKindEnum.INLINE_WIDGET, ArtifactStatusEnum.GENERATING,
                lastWidgetTitle, null, null, null, null, meta);
    }

    private static String resolveSource(String eventSource, String fallback) {
        if (eventSource != null && !eventSource.isBlank()) {
            return eventSource.trim();
        }
        return (fallback != null && !fallback.isBlank()) ? fallback.trim() : EventSourceEnum.MAIN.getCode();
    }

    private static String normalizeCallId(String callId) {
        return (callId == null || callId.isBlank()) ? "call-" + System.nanoTime() : callId;
    }

    private static String safeToolName(String name) {
        return (name == null || name.isBlank()) ? "tool" : name;
    }

    private static Map<String, Object> copyArgs(Map<String, Object> args) {
        return (args == null || args.isEmpty()) ? Collections.emptyMap() : new LinkedHashMap<>(args);
    }

    private static String buildSummary(String output, ToolCallStatusEnum status) {
        if (output == null || output.isBlank()) {
            return status == ToolCallStatusEnum.SUCCESS ? "Completed" : "Tool " + status.getWireCode();
        }
        for (String line : output.split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                return trimmed.length() > SUMMARY_MAX_CHARS ? trimmed.substring(0, SUMMARY_MAX_CHARS) + "..." : trimmed;
            }
        }
        return "Completed";
    }

    private static String buildTail(String output) {
        if (output == null || output.isEmpty()) {
            return "";
        }
        String[] lines = output.split("\\R");
        int start = Math.max(0, lines.length - TAIL_MAX_LINES);
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < lines.length; i++) {
            if (i > start) {
                sb.append('\n');
            }
            sb.append(lines[i]);
        }
        String tail = sb.toString();
        return tail.length() > TAIL_MAX_CHARS ? tail.substring(tail.length() - TAIL_MAX_CHARS) : tail;
    }

    @RequiredArgsConstructor
    private static final class PendingTool {
        private final String source;
        private final String callId;
        private final String name;
        private final StringBuilder outputBuf = new StringBuilder();
        private long execStartMs = -1L;
        private Map<String, Object> args;
        private boolean startEmitted;
        private int totalOutputChars;
    }
}
