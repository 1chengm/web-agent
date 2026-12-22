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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Task 沙箱死循环硬熔断中间件（无状态，单轮状态隔离在 {@link RuntimeContext} 中，支持长驻 {@code HarnessAgent} 高并发复用）：
 * 当同一轮次内连续 {@value #MAX_CONSECUTIVE_IDENTICAL_ERRORS} 次出现同一工具且错误指纹完全相同的失败结果时
 * （覆盖显式 {@code ToolResultState.ERROR} 与 {@code execute} 工具文本级非 0 退出码/网关 502/超时异常），
 * 立即中断执行流，避免 Token 与沙箱时长失控。
 *
 * @author mcc
 * @since 2026-12-19
 */
@RequiredArgsConstructor
public class TaskCircuitBreakerMiddleware implements MiddlewareBase {

    private static final int MAX_CONSECUTIVE_IDENTICAL_ERRORS = 5;
    private static final int FINGERPRINT_MAX_LEN = 160;
    private static final String EXECUTE_TOOL_NAME = "execute";
    private static final Pattern EXIT_CODE_PATTERN = Pattern.compile("^Exit code:\\s*(-?\\d+)", Pattern.CASE_INSENSITIVE);
    private static final List<String> SANDBOX_FAILURE_MARKERS = List.of(
            "http 502",
            "bad gateway",
            "timeoutexception",
            "timeout on blocking read",
            "agentrun mcp",
            "sandboxruntimeexception");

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
        boolean isFailure = tre.getState() == ToolResultState.ERROR
                || (tre.getState() == ToolResultState.SUCCESS
                        && EXECUTE_TOOL_NAME.equalsIgnoreCase(tre.getToolCallName())
                        && isExecuteTextFailure(resultText));

        if (!isFailure && tre.getState() == ToolResultState.SUCCESS) {
            state.consecutiveErrorCount.set(0);
            state.lastErrorFingerprint.set("");
            return;
        }
        if (isFailure) {
            String fingerprint = normalizeFingerprint(tre.getToolCallName(), resultText);
            String prev = state.lastErrorFingerprint.getAndSet(fingerprint);
            int count = fingerprint.equals(prev)
                    ? state.consecutiveErrorCount.incrementAndGet()
                    : state.consecutiveErrorCount.updateAndGet(c -> 1);
            if (count >= MAX_CONSECUTIVE_IDENTICAL_ERRORS) {
                if (mapper != null) {
                    mapper.emitStatus(source, "检测到同类工具错误连续失败，已熔断当前任务循环");
                }
                throw new IllegalStateException("任务循环熔断触发，连续失败 " + count + " 次：" + fingerprint);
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

    private static String normalizeFingerprint(String toolName, String text) {
        String trimmed = text == null ? "" : text.trim().replaceAll("\\s+", " ");
        if (trimmed.length() > FINGERPRINT_MAX_LEN) {
            trimmed = trimmed.substring(0, FINGERPRINT_MAX_LEN);
        }
        return (toolName != null ? toolName : "tool") + ":" + trimmed;
    }

    private static final class CircuitState {
        private final AtomicReference<String> lastErrorFingerprint = new AtomicReference<>("");
        private final AtomicInteger consecutiveErrorCount = new AtomicInteger(0);
        private final Map<String, StringBuilder> errorBuffers = new ConcurrentHashMap<>(8);
    }
}
