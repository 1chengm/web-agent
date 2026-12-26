package com.mcc.webagent.agent.event;

import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.agent.telemetry.TurnTelemetryProjection;
import com.mcc.webagent.agent.tool.RenderInteractiveWidgetTool;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.common.enums.ToolCallStatusEnum;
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
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AgentScope 内部事件映射协调器：
 * 作为单轮原生 {@link AgentEvent} 的唯一消费分发入口，平级驱动三个正交纯折叠器——
 * {@link MessageBlockAccumulator}（消息块归约）、{@link ToolCallTracker}（工具生命周期与审计）
 * 与 {@link TurnTelemetryProjection}（会话统计、Token 用量与上下文水位），并在遥测状态跃迁时推送实时 SSE {@code usage} 帧。
 *
 * @author mcc
 * @since 2026-11-24
 */
public class AgentEventMapper {

    private static final long WIDGET_STREAM_EMIT_INTERVAL_MS = 120L;
    private static final int WIDGET_STREAM_MIN_DELTA_CHARS = 64;
    private static final int WIDGET_STREAM_MAX_RAW_CHARS = 131_072;
    private static final String DEFAULT_WIDGET_CALL_KEY = "widget-default";

    private final Long turnId;
    private final TurnEventPublisher publisher;
    private final ToolAuditCallback auditCallback;
    private final long turnStartMs;
    private final Clock clock;
    private final ToolCallTracker toolCallTracker = new ToolCallTracker();
    private final MessageBlockAccumulator blockAccumulator = new MessageBlockAccumulator();
    private final TurnTelemetryProjection telemetryProjection;
    private final Map<String, Boolean> textDeltaSeenBySource = new ConcurrentHashMap<>(4);
    private final Map<String, WidgetStreamState> streamingWidgets = new ConcurrentHashMap<>(2);
    private volatile String latestWidgetCallId;
    private volatile Runnable stepGuard;

    private static final class WidgetStreamState {
        final long artifactId;
        final StringBuilder rawArgs = new StringBuilder(1024);
        String lastTitle = "";
        int lastEmittedCodeLen = -1;
        long lastEmitMs = 0L;

        WidgetStreamState(long artifactId) {
            this.artifactId = artifactId;
        }
    }

    public AgentEventMapper(Long turnId, TurnEventPublisher publisher, ToolAuditCallback auditCallback) {
        this(turnId, publisher, auditCallback, ModelFactory.DEFAULT_CONTEXT_WINDOW, System.currentTimeMillis());
    }

    public AgentEventMapper(
            Long turnId,
            TurnEventPublisher publisher,
            ToolAuditCallback auditCallback,
            int defaultContextWindow,
            long turnStartMs) {
        this(turnId, publisher, auditCallback, defaultContextWindow, turnStartMs, Clock.systemUTC());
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
        this.turnStartMs = turnStartMs;
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.telemetryProjection = new TurnTelemetryProjection(defaultContextWindow, this.clock);
    }

    /**
     * 处理单条 AgentScope 内部事件：先折叠至 {@link TurnTelemetryProjection}，再分发至消息块与工具追踪器。
     *
     * @param event         内部事件
     * @param defaultSource 默认事件来源枚举
     */
    public void handleAgentEvent(AgentEvent event, EventSourceEnum defaultSource) {
        if (event == null) {
            return;
        }
        boolean telemetryUpdated = telemetryProjection.apply(event);
        String source = resolveSource(event.getSource(), defaultSource.getCode());
        switch (event.getType()) {
            case THINKING_BLOCK_DELTA -> handleThinkingDelta(event, source);
            case TEXT_BLOCK_DELTA -> handleTextDelta(event, source);
            case TOOL_CALL_START -> handleToolCallStart(event, source);
            case TOOL_CALL_DELTA -> handleToolCallDelta(event);
            case TOOL_CALL_END -> handleToolCallEnd(event, source);
            case TOOL_RESULT_START -> handleToolResultStart(event, source);
            case TOOL_RESULT_TEXT_DELTA -> handleToolResultDelta(event, source);
            case TOOL_RESULT_END -> handleToolResultEnd(event, source);
            case AGENT_RESULT -> handleAgentResult(event, source);
            default -> {
                // 其他生命周期事件由遥测状态机消费
            }
        }
        if (telemetryUpdated) {
            emitUsageSnapshot();
        }
    }

    /**
     * 注册步级护栏回调（如平台配额步级防穿仓止损），每次遥测状态推进后触发。
     */
    public void setStepGuard(Runnable stepGuard) {
        this.stepGuard = stepGuard;
    }

    /**
     * 推送当前轮次最新实时 {@code usage} 增量帧（终态关闭后自动忽略，避免迟到回调写向已关闭流）。
     */
    public void emitUsageSnapshot() {
        if (telemetryProjection.isClosed()) {
            return;
        }
        long elapsedMs = Math.max(0L, clock.millis() - turnStartMs);
        publisher.publish(turnId, SseEventTypeEnum.USAGE, telemetryProjection.toUsageFrameData(elapsedMs));
        Runnable guard = this.stepGuard;
        if (guard != null) {
            guard.run();
        }
    }

    /**
     * 发送状态提示帧。
     */
    public void emitStatus(EventSourceEnum source, String text) {
        emitStatus(source.getCode(), text);
    }

    /**
     * 发送状态提示帧并追加至消息块。
     */
    public void emitStatus(String source, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        String resolvedSource = resolveSource(source, EventSourceEnum.MAIN.getCode());
        publisher.publish(turnId, SseEventTypeEnum.STATUS, new SseFramePayloads.TextFrame(resolvedSource, text).toMap());
        blockAccumulator.appendStatus(resolvedSource, text);
    }

    /**
     * 发送思考过程增量帧。
     */
    public void emitThinkingDelta(EventSourceEnum source, String delta) {
        emitThinkingDelta(source.getCode(), delta);
    }

    /**
     * 发送思考过程增量帧并合并至连续思考块。
     */
    public void emitThinkingDelta(String source, String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        String resolvedSource = resolveSource(source, EventSourceEnum.MAIN.getCode());
        publisher.publish(
                turnId,
                SseEventTypeEnum.THINKING_DELTA,
                new SseFramePayloads.TextFrame(resolvedSource, delta).toMap());
        blockAccumulator.appendTextDelta(MessageBlockTypeEnum.THINKING, resolvedSource, delta);
    }

    /**
     * 发送正文增量帧并合并至连续文本块。
     */
    public void emitTextDelta(String source, String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        String resolvedSource = resolveSource(source, EventSourceEnum.MAIN.getCode());
        publisher.publish(
                turnId,
                SseEventTypeEnum.TEXT_DELTA,
                new SseFramePayloads.TextFrame(resolvedSource, delta).toMap());
        blockAccumulator.appendTextDelta(MessageBlockTypeEnum.TEXT, resolvedSource, delta);
    }

    /**
     * 由 {@code ToolArgsCaptureMiddleware} 在工具执行前注册结构化入参，确保 {@code tool_start} 携带完整参数。
     */
    public void registerToolArgs(EventSourceEnum source, String callId, String toolName, Map<String, Object> args) {
        toolCallTracker.registerArgsAndTryStart(source.getCode(), callId, toolName, args)
                .ifPresent(this::publishToolStart);
    }

    /**
     * 发送工具开始帧（同一 {@code callId} 幂等去重）。
     */
    public void emitToolStart(String source, String callId, String name, Map<String, Object> args) {
        String resolvedSource = resolveSource(source, EventSourceEnum.MAIN.getCode());
        toolCallTracker.ensureStarted(resolvedSource, callId, name, args)
                .ifPresent(this::publishToolStart);
    }

    /**
     * 发送产物更新帧并在终态或大纲阶段落入消息块用于历史会话还原。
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

        SseFramePayloads.ArtifactUpdate payload = new SseFramePayloads.ArtifactUpdate(
                artifactId,
                kind.getCode(),
                status.getStreamCode(),
                title,
                version,
                previewUrl,
                downloadUrl,
                safeMeta);
        publisher.publish(turnId, SseEventTypeEnum.ARTIFACT_UPDATE, payload.toMap());

        if (status.isTerminal() || "outline".equals(safeMeta.get("stage"))) {
            blockAccumulator.upsertArtifact(
                    artifactId, kind, status, title, siteId, version, previewUrl, downloadUrl, safeMeta);
        }
    }

    /**
     * 复用并返回指定交互组件工具调用在流式阶段已分配的 {@code artifactId}，未命中时生成新 ID。
     */
    public long claimWidgetArtifactId(String callId) {
        WidgetStreamState claimed = null;
        if (callId != null && !callId.isBlank()) {
            claimed = streamingWidgets.remove(callId);
            if (callId.equals(latestWidgetCallId)) {
                latestWidgetCallId = null;
            }
        }
        if (claimed == null) {
            String fallbackKey = latestWidgetCallId;
            if (fallbackKey != null) {
                claimed = streamingWidgets.remove(fallbackKey);
                latestWidgetCallId = null;
            }
        }
        return claimed != null ? claimed.artifactId : RenderInteractiveWidgetTool.nextWidgetArtifactId();
    }

    public TurnTelemetryProjection telemetry() {
        return telemetryProjection;
    }

    public List<Map<String, Object>> snapshotBlocks() {
        return blockAccumulator.snapshotBlocks();
    }

    public String textPreview() {
        return blockAccumulator.textPreview();
    }

    private void handleThinkingDelta(AgentEvent event, String source) {
        if (event instanceof ThinkingBlockDeltaEvent te && te.getDelta() != null && !te.getDelta().isEmpty()) {
            emitThinkingDelta(source, te.getDelta());
        }
    }

    private void handleTextDelta(AgentEvent event, String source) {
        if (event instanceof TextBlockDeltaEvent te && te.getDelta() != null && !te.getDelta().isEmpty()) {
            textDeltaSeenBySource.put(source, Boolean.TRUE);
            emitTextDelta(source, te.getDelta());
        }
    }

    private void handleToolCallStart(AgentEvent event, String source) {
        if (event instanceof ToolCallStartEvent tc) {
            toolCallTracker.markStarted(source, tc.getToolCallId(), tc.getToolCallName());
            if (RenderInteractiveWidgetTool.TOOL_NAME.equals(tc.getToolCallName())) {
                startWidgetStream(tc.getToolCallId());
            }
        }
    }

    private void handleToolCallDelta(AgentEvent event) {
        if (!(event instanceof ToolCallDeltaEvent td)) {
            return;
        }
        String delta = td.getDelta();
        if (delta == null || delta.isEmpty()) {
            return;
        }
        WidgetStreamState state = resolveWidgetStreamState(td.getToolCallId(), td.getToolCallName());
        if (state == null) {
            return;
        }
        synchronized (state) {
            if (state.rawArgs.length() < WIDGET_STREAM_MAX_RAW_CHARS) {
                int remaining = WIDGET_STREAM_MAX_RAW_CHARS - state.rawArgs.length();
                state.rawArgs.append(delta.length() <= remaining ? delta : delta.substring(0, remaining));
            }
            emitWidgetStreamSnapshot(state, false);
        }
    }

    private void handleToolCallEnd(AgentEvent event, String source) {
        if (event instanceof ToolCallEndEvent te) {
            toolCallTracker.ensureStarted(source, te.getToolCallId(), te.getToolCallName(), null)
                    .ifPresent(this::publishToolStart);
            WidgetStreamState state = resolveWidgetStreamState(te.getToolCallId(), te.getToolCallName());
            if (state != null) {
                synchronized (state) {
                    emitWidgetStreamSnapshot(state, true);
                }
            }
        }
    }

    private WidgetStreamState startWidgetStream(String rawCallId) {
        String key = (rawCallId != null && !rawCallId.isBlank()) ? rawCallId : DEFAULT_WIDGET_CALL_KEY;
        WidgetStreamState state = streamingWidgets.computeIfAbsent(
                key, k -> new WidgetStreamState(RenderInteractiveWidgetTool.nextWidgetArtifactId()));
        latestWidgetCallId = key;
        synchronized (state) {
            if (state.lastEmitMs == 0L) {
                state.lastEmitMs = clock.millis();
                Map<String, Object> meta = new LinkedHashMap<>(4);
                meta.put("stage", "streaming");
                meta.put("code", "");
                meta.put("chars", 0);
                emitArtifactUpdate(
                        state.artifactId,
                        ArtifactKindEnum.INLINE_WIDGET,
                        ArtifactStatusEnum.GENERATING,
                        "",
                        null,
                        null,
                        null,
                        null,
                        meta);
            }
        }
        return state;
    }

    private WidgetStreamState resolveWidgetStreamState(String rawCallId, String toolName) {
        if (rawCallId != null && !rawCallId.isBlank()) {
            WidgetStreamState existing = streamingWidgets.get(rawCallId);
            if (existing != null) {
                return existing;
            }
        }
        if (RenderInteractiveWidgetTool.TOOL_NAME.equals(toolName)) {
            return startWidgetStream(rawCallId);
        }
        if ((rawCallId == null || rawCallId.isBlank()) && latestWidgetCallId != null) {
            return streamingWidgets.get(latestWidgetCallId);
        }
        return null;
    }

    private void emitWidgetStreamSnapshot(WidgetStreamState state, boolean force) {
        String raw = state.rawArgs.toString();
        String title = extractPartialJsonString(raw, "title");
        String code = extractPartialJsonString(raw, "code");
        Integer heightHint = extractPartialJsonInt(raw, "heightHint");
        long now = clock.millis();

        boolean titleChanged = !title.isEmpty() && !title.equals(state.lastTitle);
        int codeLen = code.length();
        boolean firstContent = state.lastEmittedCodeLen < 0 && (codeLen > 0 || !title.isEmpty());
        boolean enoughProgress = codeLen - state.lastEmittedCodeLen >= WIDGET_STREAM_MIN_DELTA_CHARS
                && now - state.lastEmitMs >= WIDGET_STREAM_EMIT_INTERVAL_MS;
        boolean forceHasUpdates = force && (codeLen > state.lastEmittedCodeLen || titleChanged);

        if (!firstContent && !titleChanged && !enoughProgress && !forceHasUpdates) {
            return;
        }

        state.lastEmitMs = now;
        state.lastEmittedCodeLen = codeLen;
        if (!title.isEmpty()) {
            state.lastTitle = title;
        }

        Map<String, Object> meta = new LinkedHashMap<>(6);
        meta.put("stage", "streaming");
        meta.put("code", code);
        meta.put("chars", codeLen);
        if (heightHint != null) {
            meta.put("heightHint", heightHint);
        }

        emitArtifactUpdate(
                state.artifactId,
                ArtifactKindEnum.INLINE_WIDGET,
                ArtifactStatusEnum.GENERATING,
                state.lastTitle,
                null,
                null,
                null,
                null,
                meta);
    }

    static String extractPartialJsonString(String rawJson, String fieldName) {
        if (rawJson == null || rawJson.isEmpty() || fieldName == null || fieldName.isEmpty()) {
            return "";
        }
        String needle = "\"" + fieldName + "\"";
        int len = rawJson.length();
        int searchFrom = 0;
        while (searchFrom < len) {
            int keyIdx = rawJson.indexOf(needle, searchFrom);
            if (keyIdx < 0) {
                return "";
            }
            int i = keyIdx + needle.length();
            while (i < len && Character.isWhitespace(rawJson.charAt(i))) {
                i++;
            }
            if (i >= len || rawJson.charAt(i) != ':') {
                searchFrom = keyIdx + needle.length();
                continue;
            }
            i++;
            while (i < len && Character.isWhitespace(rawJson.charAt(i))) {
                i++;
            }
            if (i >= len || rawJson.charAt(i) != '"') {
                searchFrom = keyIdx + needle.length();
                continue;
            }
            i++;
            StringBuilder out = new StringBuilder(Math.min(1024, len - i));
            while (i < len) {
                char c = rawJson.charAt(i);
                if (c == '"') {
                    return out.toString();
                }
                if (c == '\\') {
                    if (i + 1 >= len) {
                        return out.toString();
                    }
                    char esc = rawJson.charAt(i + 1);
                    switch (esc) {
                        case '"' -> out.append('"');
                        case '\\' -> out.append('\\');
                        case '/' -> out.append('/');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'u' -> {
                            if (i + 5 >= len) {
                                return out.toString();
                            }
                            String hex = rawJson.substring(i + 2, i + 6);
                            try {
                                out.append((char) Integer.parseInt(hex, 16));
                            } catch (NumberFormatException ignored) {
                                return out.toString();
                            }
                            i += 4;
                        }
                        default -> out.append(esc);
                    }
                    i += 2;
                    continue;
                }
                out.append(c);
                i++;
            }
            return out.toString();
        }
        return "";
    }

    static Integer extractPartialJsonInt(String rawJson, String fieldName) {
        if (rawJson == null || rawJson.isEmpty() || fieldName == null || fieldName.isEmpty()) {
            return null;
        }
        String needle = "\"" + fieldName + "\"";
        int keyIdx = rawJson.indexOf(needle);
        if (keyIdx < 0) {
            return null;
        }
        int len = rawJson.length();
        int i = keyIdx + needle.length();
        while (i < len && Character.isWhitespace(rawJson.charAt(i))) {
            i++;
        }
        if (i >= len || rawJson.charAt(i) != ':') {
            return null;
        }
        i++;
        while (i < len && Character.isWhitespace(rawJson.charAt(i))) {
            i++;
        }
        int start = i;
        while (i < len && Character.isDigit(rawJson.charAt(i))) {
            i++;
        }
        if (i == start || i >= len) {
            return null;
        }
        try {
            return Integer.parseInt(rawJson.substring(start, i));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void handleToolResultStart(AgentEvent event, String source) {
        if (event instanceof ToolResultStartEvent trs) {
            long eventTimeMs = TurnTelemetryProjection.parseEventTimeMs(trs.getCreatedAt(), clock);
            toolCallTracker.markExecStarted(source, trs.getToolCallId(), trs.getToolCallName(), eventTimeMs);
        }
    }

    private void handleToolResultDelta(AgentEvent event, String source) {
        if (event instanceof ToolResultTextDeltaEvent trd && trd.getDelta() != null) {
            toolCallTracker.appendOutput(source, trd.getToolCallId(), trd.getToolCallName(), trd.getDelta());
        }
    }

    private void handleToolResultEnd(AgentEvent event, String source) {
        if (!(event instanceof ToolResultEndEvent tre)) {
            return;
        }
        ToolCallStatusEnum status = ToolCallStatusEnum.fromAgentScopeState(tre.getState());
        long eventTimeMs = TurnTelemetryProjection.parseEventTimeMs(tre.getCreatedAt(), clock);
        ToolCallTracker.CompletedCall completed =
                toolCallTracker.complete(source, tre.getToolCallId(), tre.getToolCallName(), status, eventTimeMs);

        if (completed.needsStartEmit()) {
            publishToolStart(new ToolCallTracker.StartedCall(
                    completed.source(), completed.callId(), completed.name(), completed.args()));
        }

        String resolvedSource = resolveSource(completed.source(), EventSourceEnum.MAIN.getCode());
        SseFramePayloads.ToolResult payload = new SseFramePayloads.ToolResult(
                resolvedSource,
                completed.callId(),
                completed.status().getWireCode(),
                completed.summary(),
                completed.tail(),
                completed.exitCode(),
                completed.costMs());
        publisher.publish(turnId, SseEventTypeEnum.TOOL_RESULT, payload.toMap());

        blockAccumulator.completeToolCall(
                resolvedSource,
                completed.callId(),
                completed.status(),
                completed.summary(),
                completed.tail(),
                completed.exitCode(),
                completed.costMs());

        if (auditCallback != null) {
            String errMsg = completed.status() == ToolCallStatusEnum.SUCCESS ? null : completed.summary();
            auditCallback.record(
                    resolvedSource,
                    completed.callId(),
                    completed.name(),
                    completed.args(),
                    completed.status(),
                    completed.outputChars(),
                    completed.offloaded(),
                    completed.exitCode(),
                    completed.costMs(),
                    errMsg);
        }
    }

    private void handleAgentResult(AgentEvent event, String source) {
        if (event instanceof AgentResultEvent are
                && EventSourceEnum.MAIN.matches(source)
                && !Boolean.TRUE.equals(textDeltaSeenBySource.get(source))) {
            String fallbackText = extractTextContent(are.getResult());
            if (fallbackText != null && !fallbackText.isBlank()) {
                textDeltaSeenBySource.put(source, Boolean.TRUE);
                emitTextDelta(source, fallbackText);
            }
        }
    }

    private void publishToolStart(ToolCallTracker.StartedCall started) {
        String resolvedSource = resolveSource(started.source(), EventSourceEnum.MAIN.getCode());
        SseFramePayloads.ToolStart payload = new SseFramePayloads.ToolStart(
                resolvedSource, started.callId(), started.name(), started.args());
        publisher.publish(turnId, SseEventTypeEnum.TOOL_START, payload.toMap());
        blockAccumulator.appendToolCall(resolvedSource, started.callId(), started.name(), started.args());
    }

    private static String resolveSource(String eventSource, String fallback) {
        if (eventSource != null && !eventSource.isBlank()) {
            return eventSource.trim();
        }
        if (fallback != null && !fallback.isBlank()) {
            return fallback.trim();
        }
        return EventSourceEnum.MAIN.getCode();
    }

    private static String extractTextContent(Msg msg) {
        if (msg == null) {
            return null;
        }
        String direct = msg.getTextContent();
        if (direct != null && !direct.isBlank()) {
            return direct;
        }
        if (msg.getContent() != null) {
            StringBuilder sb = new StringBuilder();
            for (ContentBlock block : msg.getContent()) {
                if (block instanceof TextBlock tb && tb.getText() != null) {
                    sb.append(tb.getText());
                }
            }
            return sb.toString();
        }
        return null;
    }
}
