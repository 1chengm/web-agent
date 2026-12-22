package com.mcc.webagent.agent.model;

import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ThinkingBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link NonThinkingModelDecorator} 单元测试：
 * 验证请求侧强制关闭思考/联网、响应侧流式过滤 {@link ThinkingBlock} 及元数据透传。
 *
 * @author web-agent
 * @since 2026-12-23
 */
class NonThinkingModelDecoratorTest {

    @Test
    void forcesDisableThinkingAndSearchAndStripsThinkingBlocksFromStream() {
        Model delegate = mock(Model.class);
        when(delegate.getModelName()).thenReturn("deepseek-v4.1-flash-1214");
        when(delegate.getContextWindowSize()).thenReturn(1_000_000);

        ChatResponse pureThinkingChunk = ChatResponse.builder()
                .id("c-1")
                .content(List.of(ThinkingBlock.builder().thinking("internal chain of thought").build()))
                .build();
        ChatResponse mixedChunk = ChatResponse.builder()
                .id("c-2")
                .content(List.of(
                        ThinkingBlock.builder().thinking("more reasoning").build(),
                        TextBlock.builder().text("## SUMMARY\nConcise summary").build()))
                .metadata(Map.of("k", "v"))
                .build();
        ChatResponse terminalThinkingOnly = ChatResponse.builder()
                .id("c-3")
                .content(List.of(ThinkingBlock.builder().thinking("tail").build()))
                .usage(ChatUsage.builder().inputTokens(100).outputTokens(20).build())
                .finishReason("stop")
                .build();

        when(delegate.stream(any(), isNull(), any()))
                .thenReturn(Flux.just(pureThinkingChunk, mixedChunk, terminalThinkingOnly));

        NonThinkingModelDecorator decorator = new NonThinkingModelDecorator(delegate);
        assertThat(decorator.getModelName()).isEqualTo("deepseek-v4.1-flash-1214");
        assertThat(decorator.getContextWindowSize()).isEqualTo(1_000_000);

        GenerateOptions callerWithThinkingEnabled = GenerateOptions.builder()
                .additionalBodyParam("enable_thinking", Boolean.TRUE)
                .additionalBodyParam("enable_search", Boolean.TRUE)
                .additionalBodyParam("custom_flag", "keep")
                .build();

        List<ChatResponse> emitted = decorator.stream(
                        List.of(Msg.builder().role(MsgRole.USER).textContent("summarize").build()),
                        null,
                        callerWithThinkingEnabled)
                .collectList()
                .block();

        ArgumentCaptor<GenerateOptions> optsCaptor = ArgumentCaptor.forClass(GenerateOptions.class);
        verify(delegate).stream(any(), isNull(), optsCaptor.capture());
        Map<String, Object> bodyParams = optsCaptor.getValue().getAdditionalBodyParams();
        assertThat(bodyParams).containsEntry("enable_thinking", Boolean.FALSE);
        assertThat(bodyParams).containsEntry("enable_search", Boolean.FALSE);
        assertThat(bodyParams).containsEntry("custom_flag", "keep");

        assertThat(emitted).hasSize(2);
        assertThat(emitted.get(0).getId()).isEqualTo("c-2");
        assertThat(emitted.get(0).getContent()).hasSize(1);
        assertThat(emitted.get(0).getContent().get(0)).isInstanceOf(TextBlock.class);
        assertThat(((TextBlock) emitted.get(0).getContent().get(0)).getText()).isEqualTo("## SUMMARY\nConcise summary");
        assertThat(emitted.get(0).getMetadata()).containsEntry("k", "v");

        assertThat(emitted.get(1).getId()).isEqualTo("c-3");
        assertThat(emitted.get(1).getContent()).isEmpty();
        assertThat(emitted.get(1).getFinishReason()).isEqualTo("stop");
        assertThat(emitted.get(1).getUsage()).isNotNull();
    }

    @Test
    void injectsNonThinkingOptionsWhenCallerPassesNullOptions() {
        Model delegate = mock(Model.class);
        ChatResponse textChunk = ChatResponse.builder()
                .id("c-1")
                .content(List.of(TextBlock.builder().text("plain text").build()))
                .finishReason("stop")
                .build();
        when(delegate.stream(any(), isNull(), any())).thenReturn(Flux.just(textChunk));

        NonThinkingModelDecorator decorator = new NonThinkingModelDecorator(delegate);
        List<ChatResponse> emitted = decorator.stream(List.of(), null, null).collectList().block();

        ArgumentCaptor<GenerateOptions> optsCaptor = ArgumentCaptor.forClass(GenerateOptions.class);
        verify(delegate).stream(any(), isNull(), optsCaptor.capture());
        assertThat(optsCaptor.getValue().getAdditionalBodyParams())
                .containsEntry("enable_thinking", Boolean.FALSE)
                .containsEntry("enable_search", Boolean.FALSE);
        assertThat(emitted).containsExactly(textChunk);
    }
}
