package com.mcc.webagent.agent.middleware;

import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.common.enums.EventSourceEnum;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.MiddlewareBase;
import reactor.core.publisher.Flux;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * 工具调用拦截中间件：
 * 1. 在工具执行前将解析后的结构化参数写入 {@link AgentEventMapper}；
 * 2. 在构建沙箱模式下对连续重复同类报错执行熔断，避免 Token 失控。
 *
 * @author mcc
 * @since 2026-11-24
 */
public class BuilderCircuitBreakerMiddleware implements MiddlewareBase {

    private static final int MAX_CONSECUTIVE_IDENTICAL_ERRORS = 5;
    private static final int FINGERPRINT_MAX_LEN = 160;

    private final EventSourceEnum source;
    private final boolean circuitBreakerEnabled;
    private final AtomicReference<String> lastErrorFingerprint = new AtomicReference<>("");
    private final AtomicInteger consecutiveErrorCount = new AtomicInteger(0);
    private final Map<String, StringBuilder> errorBuffers = new ConcurrentHashMap<>(8);

    public BuilderCircuitBreakerMiddleware(EventSourceEnum source, boolean circuitBreakerEnabled) {
        this.source = source;
        this.circuitBreakerEnabled = circuitBreakerEnabled;
    }

    @Override
    public Flux<AgentEvent> onActing(
            Agent agent,
            RuntimeContext ctx,
            ActingInput input,
            Function<ActingInput, Flux<AgentEvent>> next) {

        AgentEventMapper mapper = ctx != null ? ctx.get(AgentEventMapper.class) : null;
        if (mapper != null && input != null && input.toolCalls() != null) {
            for (ToolUseBlock call : input.toolCalls()) {
                mapper.registerToolArgs(source, call.getId(), call.getName(), call.getInput());
            }
        }

        if (!circuitBreakerEnabled) {
            return next.apply(input);
        }

        return next.apply(input).doOnNext(event -> checkErrorCircuitBreaker(event, mapper));
    }

    private void checkErrorCircuitBreaker(AgentEvent event, AgentEventMapper mapper) {
        if (event instanceof ToolResultTextDeltaEvent trd && trd.getToolCallId() != null) {
            errorBuffers.computeIfAbsent(trd.getToolCallId(), k -> new StringBuilder())
                    .append(trd.getDelta() != null ? trd.getDelta() : "");
            return;
        }
        if (!(event instanceof ToolResultEndEvent tre) || tre.getToolCallId() == null) {
            return;
        }
        StringBuilder buf = errorBuffers.remove(tre.getToolCallId());
        if (tre.getState() == ToolResultState.SUCCESS) {
            consecutiveErrorCount.set(0);
            lastErrorFingerprint.set("");
            return;
        }
        if (tre.getState() == ToolResultState.ERROR) {
            String fingerprint = normalizeFingerprint(tre.getToolCallName(), buf != null ? buf.toString() : "");
            String prev = lastErrorFingerprint.getAndSet(fingerprint);
            int count = fingerprint.equals(prev)
                    ? consecutiveErrorCount.incrementAndGet()
                    : consecutiveErrorCount.updateAndGet(c -> 1);
            if (count >= MAX_CONSECUTIVE_IDENTICAL_ERRORS) {
                if (mapper != null) {
                    mapper.emitStatus(source, "检测到同类错误连续失败，已熔断当前构建循环");
                }
                throw new IllegalStateException("构建熔断触发，连续失败 " + count + " 次：" + fingerprint);
            }
        }
    }

    private static String normalizeFingerprint(String toolName, String text) {
        String trimmed = text == null ? "" : text.trim().replaceAll("\\s+", " ");
        if (trimmed.length() > FINGERPRINT_MAX_LEN) {
            trimmed = trimmed.substring(0, FINGERPRINT_MAX_LEN);
        }
        return (toolName != null ? toolName : "tool") + ":" + trimmed;
    }
}
