package com.mcc.webagent.agent.middleware;

import com.mcc.webagent.agent.context.TurnModelOptions;
import com.mcc.webagent.agent.tool.WebFetchAgentTool;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.ModelProtocolEnum;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolSchema;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 轮次级推理参数透传与跨协议隔离中间件（基于 AgentScope {@link MiddlewareBase}）：
 * <ol>
 *   <li>平台默认模型（{@code platformManaged == true}）：注入阿里云百炼 {@code enable_thinking} 与
 *       {@code enable_search} / {@code search_options}；</li>
 *   <li>用户自定义 {@code OPENAI_COMPAT} 模型：剥离百炼私有 body 参数防止第三方接口报 400，
 *       联网由 {@code web_fetch} 工具承接；</li>
 *   <li>用户自定义 {@code ANTHROPIC} 模型：剥离全部百炼私有参数，仅在开启思考且模型支持时映射原生 {@code thinkingBudget}；</li>
 *   <li>当 {@code enableWebSearch == false} 时过滤 {@code web_fetch} 工具；开启时注入联网抓取提示词。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-11-28
 */
public class TurnOptionsMiddleware implements MiddlewareBase {

    private static final int ANTHROPIC_THINKING_BUDGET_TOKENS = 4096;

    @Override
    public Flux<AgentEvent> onModelCall(
            Agent agent,
            RuntimeContext ctx,
            ModelCallInput input,
            Function<ModelCallInput, Flux<AgentEvent>> next) {

        TurnModelOptions turnOpts = resolveOptions(ctx);
        GenerateOptions overlay = buildOverlayOptions(turnOpts);
        GenerateOptions merged = overlay != null
                ? GenerateOptions.mergeOptions(overlay, input.options())
                : input.options();

        List<ToolSchema> tools = input.tools();
        if (!turnOpts.enableWebSearch() && tools != null && !tools.isEmpty()) {
            tools = tools.stream()
                    .filter(t -> t != null && !WebFetchAgentTool.TOOL_NAME.equals(t.getName()))
                    .toList();
        }

        ModelCallInput updated = new ModelCallInput(input.messages(), tools, merged, input.model());
        return next.apply(updated);
    }

    @Override
    public Mono<String> onSystemPrompt(Agent agent, RuntimeContext ctx, String systemPrompt) {
        TurnModelOptions turnOpts = resolveOptions(ctx);
        if (!turnOpts.enableWebSearch()) {
            return Mono.just(systemPrompt != null ? systemPrompt : "");
        }
        String base = systemPrompt != null ? systemPrompt : "";
        return Mono.just(base + AgentPromptConstant.WEB_SEARCH_PROMPT_APPENDIX);
    }

    public static GenerateOptions buildOverlayOptions(TurnModelOptions turnOpts) {
        if (turnOpts == null) {
            return null;
        }
        if (turnOpts.platformManaged()) {
            GenerateOptions.Builder builder = GenerateOptions.builder()
                    .additionalBodyParam("enable_thinking", turnOpts.enableThinking())
                    .additionalBodyParam("enable_search", turnOpts.enableWebSearch());
            if (turnOpts.enableWebSearch()) {
                builder.additionalBodyParam("search_options", Map.of("enable_source", Boolean.TRUE));
            }
            return builder.build();
        }
        if (turnOpts.protocol() == ModelProtocolEnum.ANTHROPIC) {
            if (turnOpts.enableThinking() && turnOpts.supportsThinking()) {
                return GenerateOptions.builder()
                        .thinkingBudget(ANTHROPIC_THINKING_BUDGET_TOKENS)
                        .build();
            }
            return null;
        }
        // 自定义 OpenAI 兼容协议：严禁注入百炼私有 enable_search / search_options / enable_thinking，避免第三方 400
        return null;
    }

    private static TurnModelOptions resolveOptions(RuntimeContext ctx) {
        TurnModelOptions opts = ctx != null ? ctx.get(TurnModelOptions.class) : null;
        return opts != null ? opts : TurnModelOptions.DEFAULT;
    }
}
