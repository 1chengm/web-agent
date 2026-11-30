package com.mcc.webagent.agent.middleware;

import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.common.enums.EventSourceEnum;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.MiddlewareBase;
import lombok.RequiredArgsConstructor;
import reactor.core.publisher.Flux;

import java.util.function.Function;

/**
 * 工具调用结构化入参前置捕获中间件：
 * 在工具真正执行前，将反序列化后的完整 {@link ToolUseBlock#getInput()} 注册到 {@link AgentEventMapper}，
 * 用于前端实时展示 {@code tool_start} 参数卡片以及工具结束后的 {@code tool_call_log} 审计落库。
 *
 * @author mcc
 * @since 2026-11-30
 */
@RequiredArgsConstructor
public class ToolArgsCaptureMiddleware implements MiddlewareBase {

    private final EventSourceEnum source;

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
        return next.apply(input);
    }
}
