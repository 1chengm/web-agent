package com.mcc.webagent.agent.event;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.constant.ChatConstant;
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
import io.agentscope.core.event.ToolCallDeltaEvent;
import io.agentscope.core.event.ToolCallEndEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatUsage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * AgentScope 内部事件映射器：将内部 {@link AgentEvent} 转换为对外 9 类标准 SSE 帧，
 * 同时汇总 UI 展示用结构化 {@code blocks}、分模型槽位 Token 用量以及工具审计回调数据。
 *
 * @author mcc
 * @since 2026-11-24
 */
public class AgentEventMapper {

    private static final int MAX_TOOL_OUTPUT_BUFFER_CHARS = 65_536;
    private static final int TAIL_MAX_LINES = 50;
    private static final int TAIL_MAX_CHARS = 2000;
    private static final int SUMMARY_MAX_CHARS = 240;
    private static final int RAW_ARGS_SNIPPET_CHARS = 500;
    private static final int PREVIEW_BUFFER_CAP = 400;

    private final Long turnId;
    private final TurnEventPublisher publisher;
    private final ObjectMapper jackson2;
    private final ToolAuditCallback auditCallback;
    private final UsageAccumulator usageAccumulator = new UsageAccumulator();
    private final AtomicInteger toolCallCount = new AtomicInteger(0);

    private final List<Map<String, Object>> blocks = new ArrayList<>(16);
    private final StringBuilder mainTextPreview = new StringBuilder();
    private final Map<String, PendingToolCall> pendingCalls = new ConcurrentHashMap<>(16);
    private final Map<String, Boolean> textDeltaSeenBySource = new ConcurrentHashMap<>(4);

    /**
     * 进行中的工具调用上下文缓存。
     */
    private static final class PendingToolCall {
        final String source;
        final String callId;
        final String name;
        final long startMs;
        final StringBuilder rawArgs = new StringBuilder();
        final StringBuilder outputBuffer = new StringBuilder();
        volatile Map<String, Object> parsedArgs;
        volatile boolean startEmitted;
        volatile int totalOutputChars;
        volatile Map<String, Object> blockRef;

        PendingToolCall(String source, String callId, String name) {
            this.source = source;
            this.callId = callId;
            this.name = name;
            this.startMs = System.currentTimeMillis();
        }
    }

    public AgentEventMapper(
            Long turnId,
            TurnEventPublisher publisher,
            ObjectMapper jackson2,
            ToolAuditCallback auditCallback) {
        this.turnId = turnId;
        this.publisher = publisher;
        this.jackson2 = jackson2;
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
            case TOOL_CALL_DELTA -> handleToolCallDelta(event, source);
            case TOOL_CALL_END -> handleToolCallEnd(event, source);
            case TOOL_RESULT_TEXT_DELTA -> handleToolResultDelta(event, source);
            case TOOL_RESULT_END -> handleToolResultEnd(event, source);
            case MODEL_CALL_END -> handleModelCallEnd(event, usageSlot);
            case AGENT_RESULT -> handleAgentResult(event, source);
            default -> {
                // 严格屏蔽其他内部生命周期事件，避免破坏对外 9 帧协议
            }
        }
    }

    /**
     * 发送状态提示帧。
     *
     * @param source 事件来源
     * @param text   状态文案
     */
    public void emitStatus(EventSourceEnum source, String text) {
        emitStatus(source.getCode(), text);
    }

    /**
     * 发送状态提示帧并追加至消息块。
     *
     * @param source 事件来源标识
     * @param text   状态文案
     */
    public void emitStatus(String source, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        String resolvedSource = resolveSource(source, EventSourceEnum.MAIN.getCode());
        Map<String, Object> data = new LinkedHashMap<>(4);
        data.put("source", resolvedSource);
        data.put("text", text);
        publisher.publish(turnId, SseEventTypeEnum.STATUS, data);

        synchronized (blocks) {
            Map<String, Object> block = new LinkedHashMap<>(4);
            block.put("type", MessageBlockTypeEnum.STATUS.getCode());
            block.put("source", resolvedSource);
            block.put("text", text);
            blocks.add(block);
        }
    }

    /**
     * 发送思考过程增量帧。
     *
     * @param source 事件来源
     * @param delta  增量文本
     */
    public void emitThinkingDelta(EventSourceEnum source, String delta) {
        emitThinkingDelta(source.getCode(), delta);
    }

    /**
     * 发送思考过程增量帧并合并至连续思考块。
     *
     * @param source 事件来源标识
     * @param delta  增量文本
     */
    public void emitThinkingDelta(String source, String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        String resolvedSource = resolveSource(source, EventSourceEnum.MAIN.getCode());
        Map<String, Object> data = new LinkedHashMap<>(4);
        data.put("source", resolvedSource);
        data.put("text", delta);
        publisher.publish(turnId, SseEventTypeEnum.THINKING_DELTA, data);

        appendMergedTextBlock(MessageBlockTypeEnum.THINKING, resolvedSource, delta);
    }

    /**
     * 发送正文增量帧并合并至连续文本块。
     *
     * @param source 事件来源标识
     * @param delta  增量文本
     */
    public void emitTextDelta(String source, String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        String resolvedSource = resolveSource(source, EventSourceEnum.MAIN.getCode());
        Map<String, Object> data = new LinkedHashMap<>(4);
        data.put("source", resolvedSource);
        data.put("text", delta);
        publisher.publish(turnId, SseEventTypeEnum.TEXT_DELTA, data);

        appendMergedTextBlock(MessageBlockTypeEnum.TEXT, resolvedSource, delta);
        if (EventSourceEnum.MAIN.matches(resolvedSource) && mainTextPreview.length() < PREVIEW_BUFFER_CAP) {
            mainTextPreview.append(delta);
        }
    }

    /**
     * 由中间件在工具执行前注册结构化入参，确保 {@code tool_start} 携带完整参数。
     *
     * @param source   事件来源
     * @param callId   调用 ID
     * @param toolName 工具名
     * @param args     入参映射
     */
    public void registerToolArgs(EventSourceEnum source, String callId, String toolName, Map<String, Object> args) {
        String id = normalizeCallId(callId);
        PendingToolCall pending = pendingCalls.computeIfAbsent(
                id, k -> new PendingToolCall(source.getCode(), k, safeName(toolName)));
        Map<String, Object> safeArgs = args != null ? new LinkedHashMap<>(args) : Collections.emptyMap();
        pending.parsedArgs = safeArgs;
        if (!pending.startEmitted) {
            emitToolStart(pending.source, id, pending.name, safeArgs);
        }
    }

    /**
     * 发送工具开始帧（同一 callId 去重，避免重复推送）。
     *
     * @param source 事件来源
     * @param callId 调用 ID
     * @param name   工具名
     * @param args   工具入参
     */
    public void emitToolStart(String source, String callId, String name, Map<String, Object> args) {
        String resolvedSource = resolveSource(source, EventSourceEnum.MAIN.getCode());
        String id = normalizeCallId(callId);
        String safeName = safeName(name);
        Map<String, Object> safeArgs = args != null ? new LinkedHashMap<>(args) : Collections.emptyMap();

        PendingToolCall pending = pendingCalls.computeIfAbsent(
                id, k -> new PendingToolCall(resolvedSource, k, safeName));
        if (pending.startEmitted) {
            return;
        }
        pending.startEmitted = true;
        pending.parsedArgs = safeArgs;
        toolCallCount.incrementAndGet();

        Map<String, Object> data = new LinkedHashMap<>(8);
        data.put("source", resolvedSource);
        data.put("callId", id);
        data.put("name", safeName);
        data.put("args", safeArgs);
        publisher.publish(turnId, SseEventTypeEnum.TOOL_START, data);

        Map<String, Object> block = new LinkedHashMap<>(8);
        block.put("type", MessageBlockTypeEnum.TOOL_CALL.getCode());
        block.put("source", resolvedSource);
        block.put("callId", id);
        block.put("name", safeName);
        block.put("args", safeArgs);
        block.put("status", ToolCallStatusEnum.RUNNING.getWireCode());
        pending.blockRef = block;

        synchronized (blocks) {
            blocks.add(block);
        }
    }

    /**
     * 发送产物更新帧并在终态时落入消息块用于历史会话还原。
     *
     * @param artifactId  产物 ID
     * @param kind        产物类型枚举
     * @param status      产物状态枚举
     * @param title       产物标题
     * @param siteId      站点 ID
     * @param version     版本号
     * @param previewUrl  不可变预览链接
     * @param downloadUrl 下载链接
     * @param meta        扩展元数据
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

        Map<String, Object> data = new LinkedHashMap<>(12);
        data.put("artifactId", artifactId);
        data.put("kind", kind.getCode());
        data.put("status", status.getStreamCode());
        data.put("title", title);
        data.put("version", version);
        data.put("previewUrl", previewUrl);
        data.put("downloadUrl", downloadUrl);
        data.put("meta", safeMeta);
        publisher.publish(turnId, SseEventTypeEnum.ARTIFACT_UPDATE, data);

        boolean shouldPersist = status.isTerminal() || "outline".equals(safeMeta.get("stage"));
        if (shouldPersist) {
            synchronized (blocks) {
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
                block.put("meta", safeMeta);

                int existingIndex = -1;
                if (artifactId != null) {
                    for (int i = 0; i < blocks.size(); i++) {
                        Map<String, Object> candidate = blocks.get(i);
                        if (MessageBlockTypeEnum.ARTIFACT.matches(candidate.get("type"))
                                && artifactId.equals(candidate.get("artifactId"))) {
                            existingIndex = i;
                            break;
                        }
                    }
                }
                if (existingIndex >= 0) {
                    blocks.set(existingIndex, block);
                } else {
                    blocks.add(block);
                }
            }
        }
    }

    public UsageAccumulator usageAccumulator() {
        return usageAccumulator;
    }

    public int toolCallCount() {
        return toolCallCount.get();
    }

    public List<Map<String, Object>> snapshotBlocks() {
        synchronized (blocks) {
            return new ArrayList<>(blocks);
        }
    }

    public String textPreview() {
        String s = mainTextPreview.toString().trim();
        if (s.length() > ChatConstant.MAX_TEXT_PREVIEW_LENGTH) {
            return s.substring(0, ChatConstant.MAX_TEXT_PREVIEW_LENGTH);
        }
        return s;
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
            String callId = normalizeCallId(tc.getToolCallId());
            pendingCalls.computeIfAbsent(callId, id -> new PendingToolCall(source, id, safeName(tc.getToolCallName())));
        }
    }

    private void handleToolCallDelta(AgentEvent event, String source) {
        if (event instanceof ToolCallDeltaEvent td && td.getDelta() != null) {
            String callId = normalizeCallId(td.getToolCallId());
            PendingToolCall pending = pendingCalls.computeIfAbsent(
                    callId, id -> new PendingToolCall(source, id, safeName(td.getToolCallName())));
            if (pending.rawArgs.length() < MAX_TOOL_OUTPUT_BUFFER_CHARS) {
                pending.rawArgs.append(td.getDelta());
            }
        }
    }

    private void handleToolCallEnd(AgentEvent event, String source) {
        if (event instanceof ToolCallEndEvent te) {
            String callId = normalizeCallId(te.getToolCallId());
            PendingToolCall pending = pendingCalls.computeIfAbsent(
                    callId, id -> new PendingToolCall(source, id, safeName(te.getToolCallName())));
            Map<String, Object> args = pending.parsedArgs != null
                    ? pending.parsedArgs
                    : parseArgsJson(pending.rawArgs.toString());
            emitToolStart(pending.source, callId, pending.name, args);
        }
    }

    private void handleToolResultDelta(AgentEvent event, String source) {
        if (event instanceof ToolResultTextDeltaEvent trd && trd.getDelta() != null) {
            String callId = normalizeCallId(trd.getToolCallId());
            PendingToolCall pending = pendingCalls.computeIfAbsent(
                    callId, id -> new PendingToolCall(source, id, safeName(trd.getToolCallName())));
            pending.totalOutputChars += trd.getDelta().length();
            if (pending.outputBuffer.length() < MAX_TOOL_OUTPUT_BUFFER_CHARS) {
                pending.outputBuffer.append(trd.getDelta());
            }
        }
    }

    private void handleToolResultEnd(AgentEvent event, String source) {
        if (!(event instanceof ToolResultEndEvent tre)) {
            return;
        }
        String callId = normalizeCallId(tre.getToolCallId());
        PendingToolCall pending = pendingCalls.remove(callId);
        String resolvedSource = pending != null ? pending.source : source;
        String toolName = pending != null ? pending.name : safeName(tre.getToolCallName());
        Map<String, Object> args = pending != null
                ? (pending.parsedArgs != null ? pending.parsedArgs : parseArgsJson(pending.rawArgs.toString()))
                : Collections.emptyMap();
        if (pending == null || !pending.startEmitted) {
            emitToolStart(resolvedSource, callId, toolName, args);
        }
        ToolCallStatusEnum status = ToolCallStatusEnum.fromAgentScopeState(tre.getState());
        String rawOutput = pending != null ? pending.outputBuffer.toString() : "";
        int outputChars = pending != null ? Math.max(pending.totalOutputChars, rawOutput.length()) : 0;
        long costMs = pending != null ? Math.max(0L, System.currentTimeMillis() - pending.startMs) : 0L;
        emitToolResult(resolvedSource, callId, toolName, args, status, rawOutput, outputChars, null, costMs,
                pending != null ? pending.blockRef : null);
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

    private void emitToolResult(
            String source,
            String callId,
            String toolName,
            Map<String, Object> args,
            ToolCallStatusEnum status,
            String rawOutput,
            int outputChars,
            Integer exitCode,
            long costMs,
            Map<String, Object> existingBlock) {

        String resolvedSource = resolveSource(source, EventSourceEnum.MAIN.getCode());
        String output = rawOutput != null ? rawOutput : "";
        String summary = buildSummary(output, status);
        String tail = buildTail(output);

        Map<String, Object> data = new LinkedHashMap<>(8);
        data.put("source", resolvedSource);
        data.put("callId", normalizeCallId(callId));
        data.put("status", status.getWireCode());
        data.put("summary", summary);
        data.put("tail", tail);
        if (exitCode != null) {
            data.put("exitCode", exitCode);
        }
        data.put("costMs", costMs);
        publisher.publish(turnId, SseEventTypeEnum.TOOL_RESULT, data);

        mergeToolResultBlock(existingBlock, resolvedSource, callId, status, summary, tail, exitCode, costMs);

        if (auditCallback != null) {
            String errMsg = status == ToolCallStatusEnum.SUCCESS ? null : summary;
            auditCallback.record(
                    resolvedSource,
                    normalizeCallId(callId),
                    safeName(toolName),
                    args,
                    status,
                    outputChars,
                    outputChars > TAIL_MAX_CHARS,
                    exitCode,
                    costMs,
                    errMsg);
        }
    }

    private void mergeToolResultBlock(
            Map<String, Object> existingBlock,
            String resolvedSource,
            String callId,
            ToolCallStatusEnum status,
            String summary,
            String tail,
            Integer exitCode,
            long costMs) {
        synchronized (blocks) {
            if (existingBlock != null) {
                existingBlock.put("status", status.getWireCode());
                existingBlock.put("summary", summary);
                existingBlock.put("tail", tail);
                if (exitCode != null) {
                    existingBlock.put("exitCode", exitCode);
                }
                existingBlock.put("costMs", costMs);
                return;
            }
            Map<String, Object> resultBlock = new LinkedHashMap<>(8);
            resultBlock.put("type", MessageBlockTypeEnum.TOOL_RESULT.getCode());
            resultBlock.put("source", resolvedSource);
            resultBlock.put("callId", normalizeCallId(callId));
            resultBlock.put("status", status.getWireCode());
            resultBlock.put("summary", summary);
            resultBlock.put("tail", tail);
            if (exitCode != null) {
                resultBlock.put("exitCode", exitCode);
            }
            resultBlock.put("costMs", costMs);
            blocks.add(resultBlock);
        }
    }

    private void appendMergedTextBlock(MessageBlockTypeEnum type, String source, String delta) {
        synchronized (blocks) {
            if (!blocks.isEmpty()) {
                Map<String, Object> last = blocks.get(blocks.size() - 1);
                if (type.matches(last.get("type")) && source.equals(last.get("source"))) {
                    String prev = String.valueOf(last.getOrDefault("text", ""));
                    last.put("text", prev + delta);
                    return;
                }
            }
            Map<String, Object> block = new LinkedHashMap<>(4);
            block.put("type", type.getCode());
            block.put("source", source);
            block.put("text", delta);
            blocks.add(block);
        }
    }

    private Map<String, Object> parseArgsJson(String raw) {
        if (raw == null || raw.isBlank() || jackson2 == null) {
            return Collections.emptyMap();
        }
        try {
            return jackson2.readValue(raw, new TypeReference<>() {});
        } catch (Exception e) {
            String snippet = raw.length() > RAW_ARGS_SNIPPET_CHARS ? raw.substring(0, RAW_ARGS_SNIPPET_CHARS) : raw;
            return Map.of("raw", snippet);
        }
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

    private static String normalizeCallId(String callId) {
        return (callId == null || callId.isBlank()) ? "call-" + System.nanoTime() : callId;
    }

    private static String safeName(String name) {
        return (name == null || name.isBlank()) ? "tool" : name;
    }

    private static String buildSummary(String output, ToolCallStatusEnum status) {
        if (output == null || output.isBlank()) {
            return status == ToolCallStatusEnum.SUCCESS ? "Completed" : "Tool " + status.getWireCode();
        }
        String[] lines = output.split("\\R");
        for (String line : lines) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                return trimmed.length() > SUMMARY_MAX_CHARS
                        ? trimmed.substring(0, SUMMARY_MAX_CHARS) + "..."
                        : trimmed;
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
