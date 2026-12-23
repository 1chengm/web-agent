package com.mcc.webagent.agent.middleware;

import com.mcc.webagent.agent.telemetry.RequestContextSnapshot;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ModelCallStartEvent;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ModelCallInput;
import reactor.core.publisher.Flux;

import java.util.Map;
import java.util.function.Function;

/**
 * 完全无状态的模型请求上下文元数据增强中间件（{@code order = -100}，位于最内层）：
 * <ol>
 *   <li>在 {@code CompactionMiddleware}、{@code ToolResultEvictionMiddleware}、{@code TurnOptionsMiddleware}
 *       及未来多供应商切模型中间件之后执行，直接观测发往模型的最终 {@link ModelCallInput}；</li>
 *   <li>仅将轻量不可变的 {@link RequestContextSnapshot} 原地挂载到框架原生 {@link ModelCallStartEvent#getMetadata()}，
 *       不插入额外事件对象，100% 保护 {@code CompactionMiddleware} 上下文溢出紧急压缩重试机制；</li>
 *   <li>零可变状态、零 {@code RuntimeContext} 耦合、零 {@code Model} 装饰器。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-12-23
 */
public class RequestContextMiddleware implements MiddlewareBase {

    public static final int ORDER = -100;

    @Override
    public int order() {
        return ORDER;
    }

    @Override
    public Flux<AgentEvent> onModelCall(
            Agent agent,
            RuntimeContext ctx,
            ModelCallInput input,
            Function<ModelCallInput, Flux<AgentEvent>> next) {
        return Flux.defer(() -> {
            Map<String, Object> metadata = RequestContextSnapshot.from(input).toMetadataMap();
            return next.apply(input).doOnNext(event -> {
                if (event instanceof ModelCallStartEvent mcs) {
                    mcs.withMetadataEntry(RequestContextSnapshot.METADATA_KEY, metadata);
                }
            });
        });
    }
}
