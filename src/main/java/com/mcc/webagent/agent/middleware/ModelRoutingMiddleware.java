package com.mcc.webagent.agent.middleware;

import com.mcc.webagent.agent.model.ModelFactory;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.model.Model;
import reactor.core.publisher.Flux;

import java.util.function.Function;

/**
 * 无状态轮次级动态模型路由中间件（{@code order = 10}，执行于 {@code TurnOptionsMiddleware}
 * 与 {@code RequestContextMiddleware(order = -100)} 之前）：
 * 按 {@link RuntimeContext} 中当轮解析出的 {@link ModelFactory.ResolvedModel} 动态替换 {@code input.model()}，
 * 使同一单例 {@code HarnessAgent} 实例可在任意轮次安全切换平台模型与用户自定义 BYOK 模型（OpenAI / Anthropic），
 * 零 Agent 缓存膨胀且不破坏下游遥测观测。
 *
 * @author web-agent
 * @since 2026-12-23
 */
public class ModelRoutingMiddleware implements MiddlewareBase {

    public static final int ORDER = 10;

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
        if (ctx == null || input == null) {
            return next.apply(input);
        }
        ModelFactory.ResolvedModel resolved = ctx.get(ModelFactory.ResolvedModel.class);
        Model targetModel = resolved != null ? resolved.getModel() : null;
        if (targetModel == null || targetModel == input.model()) {
            return next.apply(input);
        }
        ModelCallInput routed = new ModelCallInput(
                input.messages(),
                input.tools(),
                input.options(),
                targetModel);
        return next.apply(routed);
    }
}
