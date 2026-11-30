package com.mcc.webagent.agent.event;

import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.common.enums.ToolCallStatusEnum;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ToolCallEndEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatUsage;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AgentScope 内部事件映射协调器：
 * 负责将内部 {@link AgentEvent} 路由并转换为对外标准 SSE 帧，
 * 并将工具生命周期追踪、结构化消息块归约与 Token 用量统计分别委托给
 * {@link ToolCallTracker}、{@link MessageBlockAccumulator} 与 {@link UsageAccumulator}。
 *
 * @author mcc
 * @since 2026-11-24
 */
public class AgentEventMapper {

    private final Long turnId;
    private final TurnEventPublisher publisher;
    private final ToolAuditCallback auditCallback;
    private final ToolCallTracker toolCallTracker = new ToolCallTracker();
    private final MessageBlockAccumulator blockAccumulator = new MessageBlockAccumulator();
    private final UsageAccumulator usageAccumulator = new UsageAccumulator();
    private final Map<String, Boolean> textDeltaSeenBySource = new ConcurrentHashMap<>(4);

    public AgentEventMapper(Long turnId, TurnEventPublisher publisher, ToolAuditCallback auditCallback) {
        this.turnId = turnId;
        this.publisher = publisher;
        this.auditCallback = auditCallback;
    }

    /**
     * 处理单条 AgentScope 内部事件并映射为标准 SSE 帧。
     *
     * @param event         内部事件
     * @param defaultSource 默认事件来源枚举
     * @param usageSlot     Token 统计归属槽位
     */
    public void handleAgentEvent(AgentEvent event, EventSourceEnum defaultSource, ModelSlotEnum usageSlot) {
        if (event == null) {
            return;
        }
        String source = resolveSource(event.getSource(), defaultSource.getCode());
        switch (event.getType()) {
            case THINKING_BLOCK_DELTA -> handleThinkingDelta(event, source);
            case TEXT_BLOCK_DELTA -> handleTextDelta(event, source);
            case TOOL_CALL_START -> handleToolCallStart(event, source);
            case TOOL_CALL_END -> handleToolCallEnd(event, source);
            case TOOL_RESULT_TEXT_DELTA -> handleToolResultDelta(event, source);
            case TOOL_RESULT_END -> handleToolResultEnd(event, source);
            case MODEL_CALL_END -> handleModelCallEnd(event, usageSlot);
            case AGENT_RESULT -> handleAgentResult(event, source);
            default -> {
                // 严格屏蔽其他内部生命周期事件（含 TOOL_CALL_DELTA，入参已由 ToolArgsCaptureMiddleware 前置捕获）
            }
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

    public UsageAccumulator usageAccumulator() {
        return usageAccumulator;
    }

    public int toolCallCount() {
        return toolCallTracker.startedCount();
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
        }
    }

    private void handleToolCallEnd(AgentEvent event, String source) {
        if (event instanceof ToolCallEndEvent te) {
            toolCallTracker.ensureStarted(source, te.getToolCallId(), te.getToolCallName(), null)
                    .ifPresent(this::publishToolStart);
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
        ToolCallTracker.CompletedCall completed =
                toolCallTracker.complete(source, tre.getToolCallId(), tre.getToolCallName(), status);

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
                null,
                completed.costMs());
        publisher.publish(turnId, SseEventTypeEnum.TOOL_RESULT, payload.toMap());

        blockAccumulator.completeToolCall(
                resolvedSource,
                completed.callId(),
                completed.status(),
                completed.summary(),
                completed.tail(),
                null,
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
                    null,
                    completed.costMs(),
                    errMsg);
        }
    }

    private void handleModelCallEnd(AgentEvent event, ModelSlotEnum usageSlot) {
        if (event instanceof ModelCallEndEvent mce && mce.getUsage() != null) {
            ChatUsage usage = mce.getUsage();
            usageAccumulator.add(usageSlot, usage.getInputTokens(), usage.getOutputTokens());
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
