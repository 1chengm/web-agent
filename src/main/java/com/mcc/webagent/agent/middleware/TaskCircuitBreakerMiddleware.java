package com.mcc.webagent.agent.middleware;

import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.common.enums.EventSourceEnum;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.MiddlewareBase;
import lombok.RequiredArgsConstructor;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Task 沙箱死循环硬熔断中间件（无状态，单轮状态隔离在 {@link RuntimeContext} 中，支持长驻 {@code HarnessAgent} 高并发复用）：
 * <ul>
 *   <li>按工具名隔离连续错误计数，防止穿插调用无关宿主机工具（如 {@code web_fetch}）时错误清零 {@code execute} 的失败连击；</li>
 *   <li>归一化指纹时自动剥离动态 {@code RequestId}、JVM 对象哈希（{@code @hex}）与 UUID，确保同源平台错误稳定聚合；</li>
 *   <li>对欠费/鉴权拒绝等不可恢复云沙箱平台致命错误触发 2 次快速熔断，避免空转刷出海量异常堆栈。</li>
 * </ul>
 *
 * @author mcc
 * @since 2026-12-19
 */
@RequiredArgsConstructor
public class TaskCircuitBreakerMiddleware implements MiddlewareBase {

    private static final int MAX_CONSECUTIVE_IDENTICAL_ERRORS = 5;
    private static final int MAX_CONSECUTIVE_FATAL_PLATFORM_ERRORS = 2;
    private static final int FINGERPRINT_MAX_LEN = 160;
    private static final String EXECUTE_TOOL_NAME = "execute";
    private static final Pattern EXIT_CODE_PATTERN = Pattern.compile("^Exit code:\\s*(-?\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern DYNAMIC_REQUEST_ID_PATTERN = Pattern.compile(
            "\"(?:requestid|request_id)\"\\s*:\\s*\"[^\"]*\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern DYNAMIC_OBJECT_HASH_PATTERN = Pattern.compile("@[0-9a-fA-F]{4,}\\b");
    private static final Pattern DYNAMIC_UUID_PATTERN = Pattern.compile(
            "\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b");

    private static final List<String> SANDBOX_FAILURE_MARKERS = List.of(
            "http 502",
            "bad gateway",
            "timeoutexception",
            "timeout on blocking read",
            "agentrun mcp",
            "sandboxruntimeexception",
            "failed to send message",
            "current user is in debt",
            "internal sandbox error");

    private static final List<String> FATAL_PLATFORM_MARKERS = List.of(
            "current user is in debt",
            "\"code\":\"accessdenied\"",
            "\"code\": \"accessdenied\"",
            "account is in arrears",
            "no active sandbox");

    /** 仅在宿主机执行、不代表远端沙箱已恢复的工具集合 */
    private static final Set<String> HOST_ONLY_TOOLS = Set.of(
            "web_fetch",
            "memory_search",
            "memory_get",
            "memory_save",
            "session_search",
            "session_list",
            "session_history",
            "load_skill_through_path");

    private final EventSourceEnum source;

    @Override
    public Flux<AgentEvent> onActing(
            Agent agent,
            RuntimeContext ctx,
            ActingInput input,
            Function<ActingInput, Flux<AgentEvent>> next) {

        AgentEventMapper mapper = ctx != null ? ctx.get(AgentEventMapper.class) : null;
        CircuitState state = resolveState(ctx);
        return next.apply(input).doOnNext(event -> checkErrorCircuitBreaker(event, state, mapper));
    }

    private static CircuitState resolveState(RuntimeContext ctx) {
        if (ctx == null) {
            return new CircuitState();
        }
        CircuitState existing = ctx.get(CircuitState.class);
        if (existing != null) {
            return existing;
        }
        CircuitState created = new CircuitState();
        ctx.put(CircuitState.class, created);
        return created;
    }

    private void checkErrorCircuitBreaker(AgentEvent event, CircuitState state, AgentEventMapper mapper) {
        if (event instanceof ToolResultTextDeltaEvent trd && trd.getToolCallId() != null) {
            state.errorBuffers.computeIfAbsent(trd.getToolCallId(), k -> new StringBuilder())
                    .append(trd.getDelta() != null ? trd.getDelta() : "");
            return;
        }
        if (!(event instanceof ToolResultEndEvent tre) || tre.getToolCallId() == null) {
            return;
        }
        StringBuilder buf = state.errorBuffers.remove(tre.getToolCallId());
        String resultText = buf != null ? buf.toString() : "";
        String toolKey = normalizeToolKey(tre.getToolCallName());
        boolean isFailure = tre.getState() == ToolResultState.ERROR
                || (tre.getState() == ToolResultState.SUCCESS
                        && EXECUTE_TOOL_NAME.equals(toolKey)
                        && isExecuteTextFailure(resultText));

        if (!isFailure && tre.getState() == ToolResultState.SUCCESS) {
            state.toolStreaks.remove(toolKey);
            if (!HOST_ONLY_TOOLS.contains(toolKey)) {
                state.fatalPlatformErrorCount.set(0);
            }
            return;
        }
        if (isFailure) {
            String fingerprint = normalizeFingerprint(tre.getToolCallName(), resultText);
            if (isFatalPlatformFailure(resultText)) {
                int fatalCount = state.fatalPlatformErrorCount.incrementAndGet();
                if (fatalCount >= MAX_CONSECUTIVE_FATAL_PLATFORM_ERRORS) {
                    if (mapper != null) {
                        mapper.emitStatus(source, "检测到云沙箱平台级不可恢复错误，已快速熔断当前任务循环");
                    }
                    throw new IllegalStateException("沙箱平台不可恢复错误熔断触发，连续失败 " + fatalCount + " 次：" + fingerprint);
                }
            }
            ToolErrorStreak updated = state.toolStreaks.compute(toolKey, (k, existing) -> {
                if (existing != null && fingerprint.equals(existing.fingerprint())) {
                    return new ToolErrorStreak(fingerprint, existing.count() + 1);
                }
                return new ToolErrorStreak(fingerprint, 1);
            });
            if (updated != null && updated.count() >= MAX_CONSECUTIVE_IDENTICAL_ERRORS) {
                if (mapper != null) {
                    mapper.emitStatus(source, "检测到同类工具错误连续失败，已熔断当前任务循环");
                }
                throw new IllegalStateException("任务循环熔断触发，连续失败 " + updated.count() + " 次：" + fingerprint);
            }
        }
    }

    static boolean isExecuteTextFailure(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String trimmed = text.trim();
        Matcher matcher = EXIT_CODE_PATTERN.matcher(trimmed);
        if (matcher.find()) {
            try {
                if (Integer.parseInt(matcher.group(1)) != 0) {
                    return true;
                }
            } catch (NumberFormatException ignored) {
                return true;
            }
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (String marker : SANDBOX_FAILURE_MARKERS) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    static boolean isFatalPlatformFailure(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (String marker : FATAL_PLATFORM_MARKERS) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    static String normalizeFingerprint(String toolName, String text) {
        String normalized = text == null ? "" : text.trim();
        normalized = DYNAMIC_REQUEST_ID_PATTERN.matcher(normalized).replaceAll("\"RequestId\":\"*\"");
        normalized = DYNAMIC_OBJECT_HASH_PATTERN.matcher(normalized).replaceAll("@*");
        normalized = DYNAMIC_UUID_PATTERN.matcher(normalized).replaceAll("<uuid>");
        normalized = normalized.replaceAll("\\s+", " ");
        if (normalized.length() > FINGERPRINT_MAX_LEN) {
            normalized = normalized.substring(0, FINGERPRINT_MAX_LEN);
        }
        return (toolName != null ? toolName : "tool") + ":" + normalized;
    }

    private static String normalizeToolKey(String toolName) {
        return toolName != null ? toolName.trim().toLowerCase(Locale.ROOT) : "tool";
    }

    private record ToolErrorStreak(String fingerprint, int count) {
    }

    private static final class CircuitState {
        private final Map<String, ToolErrorStreak> toolStreaks = new ConcurrentHashMap<>(8);
        private final AtomicInteger fatalPlatformErrorCount = new AtomicInteger(0);
        private final Map<String, StringBuilder> errorBuffers = new ConcurrentHashMap<>(8);
    }
}
