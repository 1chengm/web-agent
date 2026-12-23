package com.mcc.webagent.agent.telemetry;

import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.model.dto.TurnTelemetryDTO;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.event.ModelCallStartEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ToolCallDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultStartEvent;
import io.agentscope.core.model.ChatUsage;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 单轮遥测与上下文纯事件流投影状态机（对齐 DeepSeek Harness {@code sessionStats} / {@code tokenUsage} /
 * {@code contextPressure} / {@code contextBreakdown} 架构哲学，取代旧 {@code UsageAccumulator}）：
 * <ul>
 *   <li>单监视器锁保护，确保多字段组合（TTFT、TPS、上下文快照、工具墙钟区间）绝对原子无撕裂读；</li>
 *   <li>严格遵守 AgentScope {@link ChatUsage} 子集语义（{@code cachedTokens}/{@code cacheCreationTokens} 为
 *       {@code inputTokens} 子集，{@code reasoningTokens} 为 {@code outputTokens} 子集，绝不重复叠加）；</li>
 *   <li>工具调用用时采用活跃区间并集（Wall-Clock Union），彻底杜绝并行工具批次导致 {@code llmMs + toolMs > elapsedMs}；</li>
 *   <li>TPS 采样增加抗失真门槛（{@code stepDecodeMs >= 50ms && contentDeltaCount >= 2 && outputTokens > 0}），
 *       根治短单帧工具调用拉爆 TPS 的失真问题；</li>
 *   <li>支持注入 {@link Clock} 实现零 {@code Thread.sleep} 的毫秒级确定性单元测试。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-23
 */
public class TurnTelemetryProjection {

    public static final long MIN_DECODE_MS_FOR_TPS = 50L;
    public static final int MIN_DELTAS_FOR_TPS = 2;

    private final int defaultContextWindow;
    private final Clock clock;

    private int promptTokens;
    private int completionTokens;
    private int cachedTokens;
    private int cacheCreationTokens;
    private int reasoningTokens;
    private int stepCount;

    private long llmMs;
    private long toolMs;
    private long ttftMs;
    private int ttftSteps;
    private long decodeMs;
    private int decodeTokens;

    private String latestModelName;
    private Integer latestContextTokens;
    private int latestContextWindow;
    private ContextBreakdown latestBreakdown;

    private OpenStep openStep;
    private final Set<String> activeToolCallIds = new HashSet<>(8);
    private long toolWindowStartMs = -1L;
    private boolean closed;

    private static final class OpenStep {
        final long startTimeMs;
        Long firstTokenTimeMs;
        int contentDeltaCount;

        OpenStep(long startTimeMs) {
            this.startTimeMs = startTimeMs;
        }
    }

    public TurnTelemetryProjection() {
        this(ModelFactory.DEFAULT_CONTEXT_WINDOW, Clock.systemUTC());
    }

    public TurnTelemetryProjection(int defaultContextWindow) {
        this(defaultContextWindow, Clock.systemUTC());
    }

    public TurnTelemetryProjection(int defaultContextWindow, Clock clock) {
        this.defaultContextWindow = defaultContextWindow > 0 ? defaultContextWindow : ModelFactory.DEFAULT_CONTEXT_WINDOW;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    /**
     * 折叠单条 AgentScope 原生事件。
     *
     * @param event 原生事件
     * @return 当发生需要推送前端 SSE {@code usage} 帧的状态跃迁时返回 {@code true}
     */
    public synchronized boolean apply(AgentEvent event) {
        if (event == null || closed) {
            return false;
        }
        long eventTimeMs = parseEventTimeMs(event.getCreatedAt(), clock);
        return switch (event.getType()) {
            case MODEL_CALL_START -> handleModelCallStart(event, eventTimeMs);
            case THINKING_BLOCK_DELTA -> handleContentDelta(
                    event instanceof ThinkingBlockDeltaEvent te ? te.getDelta() : null, eventTimeMs);
            case TEXT_BLOCK_DELTA -> handleContentDelta(
                    event instanceof TextBlockDeltaEvent te ? te.getDelta() : null, eventTimeMs);
            case TOOL_CALL_START -> handleToolCallStartDelta(eventTimeMs);
            case TOOL_CALL_DELTA -> handleContentDelta(
                    event instanceof ToolCallDeltaEvent td ? td.getDelta() : null, eventTimeMs);
            case MODEL_CALL_END -> handleModelCallEnd(event, eventTimeMs);
            case TOOL_RESULT_START -> handleToolResultStart(event, eventTimeMs);
            case TOOL_RESULT_END -> handleToolResultEnd(event, eventTimeMs);
            default -> false;
        };
    }

    /**
     * 记录辅助子流水线（如 {@code PptLlmClient} 并发分页生成）的 Token 与有效 TPS 采样：
     * <ul>
     *   <li>汇入 Token 用量、步数与达门槛的 TPS 样本；</li>
     *   <li>不重复累加 {@code llmMs}（PPT 子调用位于外层工具执行期内，其墙钟耗时已完整计入 {@code toolMs}）；</li>
     *   <li>不覆盖外层主 Agent 的 {@code contextTokens} / {@code contextWindow} / {@code breakdown}。</li>
     * </ul>
     */
    public synchronized void recordAuxiliaryCall(
            ChatUsage usage, long ttftMsSample, long decodeMsSample, int contentDeltaCount) {
        if (closed || usage == null) {
            return;
        }
        accumulateUsage(usage);
        if (ttftMsSample >= 0L) {
            this.ttftMs += ttftMsSample;
            this.ttftSteps++;
        }
        int output = Math.max(0, usage.getOutputTokens());
        if (decodeMsSample >= MIN_DECODE_MS_FOR_TPS
                && contentDeltaCount >= MIN_DELTAS_FOR_TPS
                && output > 0) {
            this.decodeMs += decodeMsSample;
            this.decodeTokens += output;
        }
    }

    /**
     * 终态收尾：结算中途被中断但已输出首字的步骤、截断未闭合的工具墙钟区间，并锁定防止迟到写入。
     */
    public synchronized void close(long endTimeMs) {
        if (closed) {
            return;
        }
        if (openStep != null) {
            if (openStep.firstTokenTimeMs != null) {
                llmMs += Math.max(0L, endTimeMs - openStep.startTimeMs);
                ttftMs += Math.max(0L, openStep.firstTokenTimeMs - openStep.startTimeMs);
                ttftSteps++;
            }
            openStep = null;
        }
        if (!activeToolCallIds.isEmpty() && toolWindowStartMs > 0L) {
            toolMs += Math.max(0L, endTimeMs - toolWindowStartMs);
            activeToolCallIds.clear();
            toolWindowStartMs = -1L;
        }
        closed = true;
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    public synchronized int totalPromptTokens() {
        return promptTokens;
    }

    public synchronized int totalCompletionTokens() {
        return completionTokens;
    }

    public synchronized int cachedTokens() {
        return cachedTokens;
    }

    public synchronized int cacheCreationTokens() {
        return cacheCreationTokens;
    }

    public synchronized int reasoningTokens() {
        return reasoningTokens;
    }

    public synchronized int stepCount() {
        return stepCount;
    }

    public synchronized String latestModelName() {
        return latestModelName;
    }

    public synchronized long llmMs() {
        return llmMs;
    }

    public synchronized long toolMs() {
        return toolMs;
    }

    public synchronized long ttftMs() {
        return ttftMs;
    }

    public synchronized int ttftSteps() {
        return ttftSteps;
    }

    public synchronized long decodeMs() {
        return decodeMs;
    }

    public synchronized int decodeTokens() {
        return decodeTokens;
    }

    /**
     * 构造用于 {@code chat_turn.telemetry jsonb} 持久化的强类型快照（无有效遥测数据时返回 {@code null}）。
     */
    public synchronized TurnTelemetryDTO toTelemetryDto() {
        boolean hasAny = llmMs > 0L || toolMs > 0L || ttftSteps > 0 || decodeMs > 0L
                || latestContextTokens != null || latestBreakdown != null;
        if (!hasAny) {
            return null;
        }
        Integer effectiveWindow = latestContextTokens != null ? resolveContextWindow() : null;
        return new TurnTelemetryDTO(
                llmMs,
                toolMs,
                ttftMs,
                ttftSteps,
                decodeMs,
                decodeTokens,
                latestContextTokens,
                effectiveWindow,
                latestBreakdown != null ? latestBreakdown.toDto() : null);
    }

    /**
     * 组装标准 SSE {@code usage} 帧载荷（兼顾实时增量推送与终态定稿，向后兼容旧字段）。
     */
    public synchronized Map<String, Object> toUsageFrameData(long elapsedMs) {
        Map<String, Object> data = new LinkedHashMap<>(12);
        data.put("promptTokens", promptTokens);
        data.put("completionTokens", completionTokens);
        data.put("cachedTokens", cachedTokens);
        data.put("cacheCreationTokens", cacheCreationTokens);
        data.put("reasoningTokens", reasoningTokens);
        data.put("elapsedMs", Math.max(0L, elapsedMs));

        Map<String, Object> turnStats = new LinkedHashMap<>(8);
        turnStats.put("steps", stepCount);
        turnStats.put("llmMs", llmMs);
        turnStats.put("toolMs", toolMs);
        turnStats.put("ttftMs", ttftMs);
        turnStats.put("ttftSteps", ttftSteps);
        turnStats.put("decodeMs", decodeMs);
        turnStats.put("decodeTokens", decodeTokens);
        data.put("turnStats", turnStats);

        if (latestContextTokens != null && latestContextTokens > 0) {
            Map<String, Object> ctx = new LinkedHashMap<>(4);
            ctx.put("usedTokens", latestContextTokens);
            ctx.put("contextWindow", resolveContextWindow());
            if (latestBreakdown != null) {
                ctx.put("breakdown", latestBreakdown.toMap());
            }
            data.put("context", ctx);
        }
        return data;
    }

    /**
     * 解析 AgentScope 原生事件的 ISO-8601 {@code createdAt} 时间戳，无法解析时回退至 {@code clock.millis()}。
     */
    public static long parseEventTimeMs(String createdAt, Clock clock) {
        if (createdAt != null && !createdAt.isBlank()) {
            try {
                return Instant.parse(createdAt.trim()).toEpochMilli();
            } catch (Exception ignored) {
                // 回退当前时钟
            }
        }
        return (clock != null ? clock : Clock.systemUTC()).millis();
    }

    private boolean handleModelCallStart(AgentEvent event, long eventTimeMs) {
        if (!(event instanceof ModelCallStartEvent)) {
            return false;
        }
        openStep = new OpenStep(eventTimeMs);
        Map<String, Object> meta = event.getMetadata();
        if (meta != null && meta.containsKey(RequestContextSnapshot.METADATA_KEY)) {
            RequestContextSnapshot snap =
                    RequestContextSnapshot.fromMetadataMap(meta.get(RequestContextSnapshot.METADATA_KEY));
            if (snap != null) {
                if (snap.modelName() != null && !snap.modelName().isBlank()) {
                    latestModelName = snap.modelName();
                }
                if (snap.contextWindow() > 0) {
                    latestContextWindow = snap.contextWindow();
                }
                if (snap.breakdown() != null) {
                    latestBreakdown = snap.breakdown();
                }
            }
        }
        return false;
    }

    private boolean handleContentDelta(String delta, long eventTimeMs) {
        if (openStep == null || delta == null || delta.isEmpty()) {
            return false;
        }
        if (openStep.firstTokenTimeMs == null) {
            openStep.firstTokenTimeMs = eventTimeMs;
        }
        openStep.contentDeltaCount++;
        return false;
    }

    private boolean handleToolCallStartDelta(long eventTimeMs) {
        if (openStep == null) {
            return false;
        }
        if (openStep.firstTokenTimeMs == null) {
            openStep.firstTokenTimeMs = eventTimeMs;
        }
        openStep.contentDeltaCount++;
        return false;
    }

    private boolean handleModelCallEnd(AgentEvent event, long eventTimeMs) {
        if (!(event instanceof ModelCallEndEvent mce)) {
            return false;
        }
        ChatUsage usage = mce.getUsage();
        OpenStep step = openStep;
        openStep = null;

        if (step != null) {
            llmMs += Math.max(0L, eventTimeMs - step.startTimeMs);
            if (step.firstTokenTimeMs != null) {
                ttftMs += Math.max(0L, step.firstTokenTimeMs - step.startTimeMs);
                ttftSteps++;
                int output = usage != null ? Math.max(0, usage.getOutputTokens()) : 0;
                long stepDecodeMs = Math.max(0L, eventTimeMs - step.firstTokenTimeMs);
                if (stepDecodeMs >= MIN_DECODE_MS_FOR_TPS
                        && step.contentDeltaCount >= MIN_DELTAS_FOR_TPS
                        && output > 0) {
                    decodeMs += stepDecodeMs;
                    decodeTokens += output;
                }
            }
        } else if (usage != null && usage.getTime() > 0.0d) {
            llmMs += Math.round(usage.getTime() * 1000.0d);
        }

        if (usage != null) {
            accumulateUsage(usage);
            int input = Math.max(0, usage.getInputTokens());
            if (input > 0) {
                latestContextTokens = input;
            } else if (latestBreakdown != null && latestBreakdown.total() > 0) {
                latestContextTokens = latestBreakdown.total();
            }
            return true;
        }
        return step != null;
    }

    private boolean handleToolResultStart(AgentEvent event, long eventTimeMs) {
        if (!(event instanceof ToolResultStartEvent trs)) {
            return false;
        }
        String callId = normalizeCallId(trs.getToolCallId());
        if (activeToolCallIds.isEmpty()) {
            toolWindowStartMs = eventTimeMs;
        }
        activeToolCallIds.add(callId);
        return false;
    }

    private boolean handleToolResultEnd(AgentEvent event, long eventTimeMs) {
        if (!(event instanceof ToolResultEndEvent tre)) {
            return false;
        }
        String callId = normalizeCallId(tre.getToolCallId());
        if (!activeToolCallIds.remove(callId)) {
            return false;
        }
        if (activeToolCallIds.isEmpty() && toolWindowStartMs > 0L) {
            long delta = Math.max(0L, eventTimeMs - toolWindowStartMs);
            toolMs += delta;
            toolWindowStartMs = -1L;
            return true;
        }
        return false;
    }

    private void accumulateUsage(ChatUsage usage) {
        int input = Math.max(0, usage.getInputTokens());
        int output = Math.max(0, usage.getOutputTokens());
        int rawCached = Math.max(0, usage.getCachedTokens());
        int rawCreation = Math.max(0, usage.getCacheCreationTokens());
        int rawReasoning = Math.max(0, usage.getReasoningTokens());

        // 严格遵循子集契约防脏数据溢出：cached + cacheCreation <= input，reasoning <= output
        int boundedCached = Math.min(rawCached, input);
        int boundedCreation = Math.min(rawCreation, Math.max(0, input - boundedCached));
        int boundedReasoning = Math.min(rawReasoning, output);

        promptTokens += input;
        completionTokens += output;
        cachedTokens += boundedCached;
        cacheCreationTokens += boundedCreation;
        reasoningTokens += boundedReasoning;
        stepCount++;
    }

    private int resolveContextWindow() {
        return latestContextWindow > 0 ? latestContextWindow : defaultContextWindow;
    }

    private static String normalizeCallId(String callId) {
        return (callId == null || callId.isBlank()) ? "__anonymous__" : callId.trim();
    }
}
