package com.mcc.webagent.agent.middleware;

import com.mcc.webagent.agent.context.TurnModelOptions;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.common.enums.ModelProtocolEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ModelRoutingMiddleware} 与 {@link TurnOptionsMiddleware} 跨协议隔离与动态切模型单元测试。
 */
class ModelRoutingAndTurnOptionsTest {

    @Test
    void routingMiddlewareReplacesModelFromRuntimeContext() {
        Model defaultModel = Mockito.mock(Model.class);
        Model customModel = Mockito.mock(Model.class);
        ModelFactory.ResolvedModel resolved = new ModelFactory.ResolvedModel(
                ModelSlotEnum.CHAT, "custom:magpie", "claude-sonnet-4-5", customModel,
                ModelFactory.DEFAULT_CONTEXT_WINDOW, ModelProtocolEnum.ANTHROPIC, false, true, "provider:7:claude-sonnet-4-5");

        RuntimeContext rc = RuntimeContext.builder().userId("1").sessionId("chat-1").build();
        rc.put(ModelFactory.ResolvedModel.class, resolved);

        AtomicReference<ModelCallInput> captured = new AtomicReference<>();
        ModelRoutingMiddleware mw = new ModelRoutingMiddleware();
        ModelCallInput input = new ModelCallInput(List.of(), List.of(), GenerateOptions.builder().build(), defaultModel);

        mw.onModelCall(null, rc, input, nextInput -> {
            captured.set(nextInput);
            return Flux.empty();
        }).blockLast();

        assertThat(mw.order()).isEqualTo(10);
        assertThat(captured.get()).isNotNull();
        assertThat(captured.get().model()).isSameAs(customModel);
    }

    @Test
    void turnOptionsIsolatesBailianParamsForCustomProtocols() {
        GenerateOptions platformOpts = TurnOptionsMiddleware.buildOverlayOptions(
                new TurnModelOptions(true, true, ModelProtocolEnum.OPENAI_COMPAT, true, true));
        assertThat(platformOpts).isNotNull();
        assertThat(platformOpts.getAdditionalBodyParams())
                .containsEntry("enable_thinking", true)
                .containsEntry("enable_search", true)
                .containsKey("search_options");

        // 自定义 OpenAI 兼容协议：彻底剥离百炼私有参数
        GenerateOptions customOpenAiOpts = TurnOptionsMiddleware.buildOverlayOptions(
                new TurnModelOptions(true, true, ModelProtocolEnum.OPENAI_COMPAT, false, true));
        assertThat(customOpenAiOpts).isNull();

        // 自定义 Anthropic 协议且开启思考+支持思考：映射原生 thinkingBudget，不带百炼私有参数
        GenerateOptions customAnthropicThinking = TurnOptionsMiddleware.buildOverlayOptions(
                new TurnModelOptions(true, true, ModelProtocolEnum.ANTHROPIC, false, true));
        assertThat(customAnthropicThinking).isNotNull();
        assertThat(customAnthropicThinking.getThinkingBudget()).isGreaterThan(0);
        assertThat(customAnthropicThinking.getAdditionalBodyParams()).isEmpty();

        // 自定义 Anthropic 未支持思考时返回 null
        GenerateOptions customAnthropicNoThink = TurnOptionsMiddleware.buildOverlayOptions(
                new TurnModelOptions(true, true, ModelProtocolEnum.ANTHROPIC, false, false));
        assertThat(customAnthropicNoThink).isNull();
    }
}
