package com.mcc.webagent.agent.middleware;

import com.mcc.webagent.agent.context.TurnModelOptions;
import com.mcc.webagent.agent.tool.WebFetchAgentTool;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class TurnOptionsMiddlewareTest {

    @Test
    void defaultsToThinkingAndWebSearchOnWhenOptionsOmitted() {
        assertThat(TurnModelOptions.DEFAULT).isEqualTo(new TurnModelOptions(true, true));
        assertThat(TurnModelOptions.of(null, null)).isEqualTo(new TurnModelOptions(true, true));
        assertThat(TurnModelOptions.of(false, false)).isEqualTo(new TurnModelOptions(false, false));

        TurnOptionsMiddleware middleware = new TurnOptionsMiddleware();
        RuntimeContext ctx = RuntimeContext.builder().userId("1").sessionId("s-default").build();

        ToolSchema memoryTool = ToolSchema.builder().name("memory_search").description("search memory").build();
        ToolSchema fetchTool = ToolSchema.builder().name(WebFetchAgentTool.TOOL_NAME).description("fetch web page").build();
        ModelCallInput input = new ModelCallInput(List.of(), List.of(memoryTool, fetchTool), null, null);

        AtomicReference<ModelCallInput> captured = new AtomicReference<>();
        middleware.onModelCall(null, ctx, input, nextInput -> {
            captured.set(nextInput);
            return Flux.empty();
        }).blockLast();

        ModelCallInput out = captured.get();
        assertThat(out).isNotNull();
        assertThat(out.options().getAdditionalBodyParams())
                .containsEntry("enable_thinking", Boolean.TRUE)
                .containsEntry("enable_search", Boolean.TRUE)
                .containsEntry("search_options", Map.of("enable_source", Boolean.TRUE));
        assertThat(out.tools()).extracting(ToolSchema::getName)
                .containsExactly("memory_search", WebFetchAgentTool.TOOL_NAME);
        assertThat(middleware.onSystemPrompt(null, ctx, "base").block())
                .contains("base")
                .contains("web_fetch");
    }

    @Test
    void filtersWebFetchWhenWebSearchExplicitlyOff() {
        TurnOptionsMiddleware middleware = new TurnOptionsMiddleware();
        RuntimeContext ctx = RuntimeContext.builder().userId("1").sessionId("s-1").build();
        ctx.put(TurnModelOptions.class, new TurnModelOptions(true, false));

        ToolSchema memoryTool = ToolSchema.builder().name("memory_search").description("search memory").build();
        ToolSchema fetchTool = ToolSchema.builder().name(WebFetchAgentTool.TOOL_NAME).description("fetch web page").build();
        ModelCallInput input = new ModelCallInput(List.of(), List.of(memoryTool, fetchTool), null, null);

        AtomicReference<ModelCallInput> captured = new AtomicReference<>();
        middleware.onModelCall(null, ctx, input, nextInput -> {
            captured.set(nextInput);
            return Flux.empty();
        }).blockLast();

        ModelCallInput out = captured.get();
        assertThat(out).isNotNull();
        assertThat(out.options().getAdditionalBodyParams())
                .containsEntry("enable_thinking", Boolean.TRUE)
                .containsEntry("enable_search", Boolean.FALSE)
                .doesNotContainKey("search_options");
        assertThat(out.tools()).extracting(ToolSchema::getName).containsExactly("memory_search");
        assertThat(middleware.onSystemPrompt(null, ctx, "base").block()).isEqualTo("base");
    }

    @Test
    void enablesBailianSearchAndKeepsWebFetchWhenWebSearchOnAndThinkingOff() {
        TurnOptionsMiddleware middleware = new TurnOptionsMiddleware();
        RuntimeContext ctx = RuntimeContext.builder().userId("1").sessionId("s-2").build();
        ctx.put(TurnModelOptions.class, new TurnModelOptions(false, true));

        ToolSchema memoryTool = ToolSchema.builder().name("memory_search").description("search memory").build();
        ToolSchema fetchTool = ToolSchema.builder().name(WebFetchAgentTool.TOOL_NAME).description("fetch web page").build();
        GenerateOptions existing = GenerateOptions.builder().temperature(0.7).build();
        ModelCallInput input = new ModelCallInput(List.of(), List.of(memoryTool, fetchTool), existing, null);

        AtomicReference<ModelCallInput> captured = new AtomicReference<>();
        middleware.onModelCall(null, ctx, input, nextInput -> {
            captured.set(nextInput);
            return Flux.empty();
        }).blockLast();

        ModelCallInput out = captured.get();
        assertThat(out).isNotNull();
        assertThat(out.options().getTemperature()).isEqualTo(0.7);
        assertThat(out.options().getAdditionalBodyParams())
                .containsEntry("enable_thinking", Boolean.FALSE)
                .containsEntry("enable_search", Boolean.TRUE)
                .containsEntry("search_options", Map.of("enable_source", Boolean.TRUE));
        assertThat(out.tools()).extracting(ToolSchema::getName)
                .containsExactly("memory_search", WebFetchAgentTool.TOOL_NAME);
        assertThat(middleware.onSystemPrompt(null, ctx, "base").block())
                .contains("base")
                .contains("web_fetch");
    }
}
