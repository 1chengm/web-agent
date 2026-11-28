package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.tool.WebFetchAgentTool;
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
 * 轮次级推理参数透传中间件（基于 AgentScope {@link MiddlewareBase}）：
 * <ol>
 *   <li>从 {@link RuntimeContext} 读取当轮 {@link TurnModelOptions}；</li>
 *   <li>动态将 {@code enable_thinking} 与阿里云百炼内置联网搜索参数 {@code enable_search} / {@code search_options}
 *       合并注入到 {@link GenerateOptions#getAdditionalBodyParams()}；</li>
 *   <li>当 {@code enableWebSearch == false} 时从当轮可见工具列表过滤 {@code web_fetch}，关闭时不暴露抓取工具；
 *       当 {@code enableWebSearch == true} 时同步注入联网搜索与网页抓取系统提示词。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-11-28
 */
public class TurnOptionsMiddleware implements MiddlewareBase {

    private static final String WEB_SEARCH_PROMPT_APPENDIX = """

            [本轮联网搜索与网页抓取已开启]
            - 你已启用模型内置联网搜索能力，遇到实时资讯、最新文档、事实核验或外部产品参考时可直接结合搜索结果作答，并在适当处注明信息来源。
            - 当用户提供了具体网页链接，或需要深入阅读某篇技术文档/网页原文时，请调用 web_fetch(url) 抓取正文后再给出准确回答。""";

    @Override
    public Flux<AgentEvent> onModelCall(
            Agent agent,
            RuntimeContext ctx,
            ModelCallInput input,
            Function<ModelCallInput, Flux<AgentEvent>> next) {

        TurnModelOptions turnOpts = resolveOptions(ctx);
        GenerateOptions overlay = buildOverlayOptions(turnOpts);
        GenerateOptions merged = GenerateOptions.mergeOptions(overlay, input.options());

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
        return Mono.just(base + WEB_SEARCH_PROMPT_APPENDIX);
    }

    static GenerateOptions buildOverlayOptions(TurnModelOptions turnOpts) {
        GenerateOptions.Builder builder = GenerateOptions.builder()
                .additionalBodyParam("enable_thinking", turnOpts.enableThinking())
                .additionalBodyParam("enable_search", turnOpts.enableWebSearch());
        if (turnOpts.enableWebSearch()) {
            builder.additionalBodyParam("search_options", Map.of("enable_source", Boolean.TRUE));
        }
        return builder.build();
    }

    private static TurnModelOptions resolveOptions(RuntimeContext ctx) {
        TurnModelOptions opts = ctx != null ? ctx.get(TurnModelOptions.class) : null;
        return opts != null ? opts : TurnModelOptions.DEFAULT;
    }
}
