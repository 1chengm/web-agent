package com.mcc.webagent.agent.event;

import com.mcc.webagent.common.enums.ToolCallStatusEnum;
import com.mcc.webagent.common.util.ToolOutputParser;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进行中工具调用的生命周期追踪器：
 * 负责记录工具真实执行耗时（以框架原生 {@code TOOL_RESULT_START} 为起点，不再误将 LLM 吐参时间算入工具耗时）、
 * 合并前置中间件注入的结构化入参、按幂等规则去重 {@code tool_start} 触发时机、提取 {@code execute} 退出码，
 * 以及对工具流式输出进行限长缓冲和摘要/尾部日志裁剪。
 *
 * @author mcc
 * @since 2026-12-01
 */
final class ToolCallTracker {

    private static final int MAX_TOOL_OUTPUT_BUFFER_CHARS = 65_536;
    private static final int TAIL_MAX_LINES = 50;
    private static final int TAIL_MAX_CHARS = 2000;
    private static final int SUMMARY_MAX_CHARS = 240;

    private final Map<String, PendingCall> pendingCalls = new ConcurrentHashMap<>(16);

    /**
     * 首次触发 {@code tool_start} 所需的不可变快照。
     */
    record StartedCall(String source, String callId, String name, Map<String, Object> args) {
    }

    /**
     * 工具执行完成后的汇总结果快照。
     */
    record CompletedCall(
            String source,
            String callId,
            String name,
            Map<String, Object> args,
            boolean needsStartEmit,
            ToolCallStatusEnum status,
            String summary,
            String tail,
            int outputChars,
            boolean offloaded,
            Integer exitCode,
            long costMs) {
    }

    private static final class PendingCall {
        final String source;
        final String callId;
        final String name;
        final StringBuilder outputBuffer = new StringBuilder();
        long execStartMs = -1L;
        Map<String, Object> args;
        boolean startEmitted;
        int totalOutputChars;

        PendingCall(String source, String callId, String name) {
            this.source = source;
            this.callId = callId;
            this.name = name;
        }
    }

    /**
     * 登记工具占位（对应 {@code TOOL_CALL_START}，此时 LLM 仍在生成参数，不启动执行计时）。
     */
    void markStarted(String source, String callId, String toolName) {
        String id = normalizeCallId(callId);
        pendingCalls.computeIfAbsent(id, k -> new PendingCall(source, k, safeName(toolName)));
    }

    /**
     * 在框架原生 {@code TOOL_RESULT_START} 到达时精确打点工具真实执行起点。
     */
    void markExecStarted(String source, String callId, String toolName, long eventTimeMs) {
        String id = normalizeCallId(callId);
        PendingCall pending = pendingCalls.computeIfAbsent(
                id, k -> new PendingCall(source, k, safeName(toolName)));
        synchronized (pending) {
            pending.execStartMs = eventTimeMs;
        }
    }

    /**
     * 登记由中间件捕获的结构化入参；若尚未发出 {@code tool_start} 则返回首次发送快照。
     */
    Optional<StartedCall> registerArgsAndTryStart(
            String source,
            String callId,
            String toolName,
            Map<String, Object> args) {
        String id = normalizeCallId(callId);
        PendingCall pending = pendingCalls.computeIfAbsent(
                id, k -> new PendingCall(source, k, safeName(toolName)));
        Map<String, Object> safeArgs = copyArgs(args);
        synchronized (pending) {
            pending.args = safeArgs;
            if (pending.execStartMs < 0L) {
                pending.execStartMs = System.currentTimeMillis();
            }
            if (pending.startEmitted) {
                return Optional.empty();
            }
            pending.startEmitted = true;
            return Optional.of(new StartedCall(pending.source, id, pending.name, safeArgs));
        }
    }

    /**
     * 确保已触发 {@code tool_start}（幂等去重，同一 {@code callId} 最多返回一次）。
     */
    Optional<StartedCall> ensureStarted(
            String source,
            String callId,
            String toolName,
            Map<String, Object> fallbackArgs) {
        String id = normalizeCallId(callId);
        PendingCall pending = pendingCalls.computeIfAbsent(
                id, k -> new PendingCall(source, k, safeName(toolName)));
        synchronized (pending) {
            if (pending.startEmitted) {
                return Optional.empty();
            }
            if (pending.args == null) {
                pending.args = copyArgs(fallbackArgs);
            }
            pending.startEmitted = true;
            return Optional.of(new StartedCall(pending.source, id, pending.name, pending.args));
        }
    }

    /**
     * 追加工具标准输出增量并统计真实总字符数。
     */
    void appendOutput(String source, String callId, String toolName, String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        String id = normalizeCallId(callId);
        PendingCall pending = pendingCalls.computeIfAbsent(
                id, k -> new PendingCall(source, k, safeName(toolName)));
        synchronized (pending) {
            pending.totalOutputChars += delta.length();
            if (pending.outputBuffer.length() < MAX_TOOL_OUTPUT_BUFFER_CHARS) {
                pending.outputBuffer.append(delta);
            }
        }
    }

    /**
     * 完结指定工具调用，移除进行中缓存并计算摘要、尾部日志、退出码与耗时。
     */
    CompletedCall complete(
            String source, String callId, String toolName, ToolCallStatusEnum status, long eventTimeMs) {
        String id = normalizeCallId(callId);
        PendingCall pending = pendingCalls.remove(id);
        if (pending == null) {
            return new CompletedCall(
                    source,
                    id,
                    safeName(toolName),
                    Collections.emptyMap(),
                    true,
                    status,
                    buildSummary("", status),
                    "",
                    0,
                    false,
                    null,
                    0L);
        }
        synchronized (pending) {
            boolean needsStartEmit = !pending.startEmitted;
            if (needsStartEmit) {
                pending.startEmitted = true;
            }
            Map<String, Object> resolvedArgs = pending.args != null ? pending.args : Collections.emptyMap();
            String rawOutput = pending.outputBuffer.toString();
            int outputChars = Math.max(pending.totalOutputChars, rawOutput.length());
            long costMs = pending.execStartMs > 0L ? Math.max(0L, eventTimeMs - pending.execStartMs) : 0L;
            Integer exitCode = ToolOutputParser.extractExecuteExitCode(pending.name, rawOutput);
            return new CompletedCall(
                    pending.source,
                    id,
                    pending.name,
                    resolvedArgs,
                    needsStartEmit,
                    status,
                    buildSummary(rawOutput, status),
                    buildTail(rawOutput),
                    outputChars,
                    outputChars > TAIL_MAX_CHARS,
                    exitCode,
                    costMs);
        }
    }

    static String normalizeCallId(String callId) {
        return (callId == null || callId.isBlank()) ? "call-" + System.nanoTime() : callId;
    }

    static String safeName(String name) {
        return (name == null || name.isBlank()) ? "tool" : name;
    }

    private static Map<String, Object> copyArgs(Map<String, Object> args) {
        return (args == null || args.isEmpty()) ? Collections.emptyMap() : new LinkedHashMap<>(args);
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
}
