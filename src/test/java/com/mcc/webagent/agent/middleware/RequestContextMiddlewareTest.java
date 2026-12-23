package com.mcc.webagent.agent.middleware;

import com.mcc.webagent.agent.telemetry.RequestContextSnapshot;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ModelCallStartEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * {@link RequestContextMiddleware} 无状态原地元数据增强、{@code order == -100} 与高并发隔离单元测试。
 *
 * @author web-agent
 * @since 2026-12-23
 */
class RequestContextMiddlewareTest {

    @Test
    void runsInnermostAndEnrichesModelCallStartInPlaceWithoutExtraEvents() {
        RequestContextMiddleware middleware = new RequestContextMiddleware();
        assertThat(middleware.order()).isEqualTo(-100);

        Model model = Mockito.mock(Model.class);
        when(model.getModelName()).thenReturn("qwen4-max");
        when(model.getContextWindowSize()).thenReturn(200_000);

        Msg sysMsg = Msg.builder().role(MsgRole.SYSTEM).content(TextBlock.builder().text("你是一个严谨的助手").build()).build();
        Msg userMsg = Msg.builder().role(MsgRole.USER).content(TextBlock.builder().text("帮我分析代码").build()).build();
        ToolSchema tool = ToolSchema.builder()
                .name("execute")
                .description("Run shell commands in sandbox")
                .parameters(Map.of("type", "object", "properties", Map.of("command", Map.of("type", "string"))))
                .build();

        ModelCallInput input = Mockito.mock(ModelCallInput.class);
        when(input.model()).thenReturn(model);
        when(input.messages()).thenReturn(List.of(sysMsg, userMsg));
        when(input.tools()).thenReturn(List.of(tool));

        List<AgentEvent> events = middleware.onModelCall(
                        null,
                        null,
                        input,
                        in -> Flux.just(
                                new ModelCallStartEvent("r1"),
                                new TextBlockDeltaEvent("r1", "b1", "ok")))
                .collectList()
                .block();

        // 不插入额外事件，严格保持 2 个事件以保护 CompactionMiddleware 溢出重试判定
        assertThat(events).hasSize(2);
        assertThat(events.get(0)).isInstanceOf(ModelCallStartEvent.class);

        Map<String, Object> meta = events.get(0).getMetadata();
        assertThat(meta).containsKey(RequestContextSnapshot.METADATA_KEY);
        RequestContextSnapshot snapshot =
                RequestContextSnapshot.fromMetadataMap(meta.get(RequestContextSnapshot.METADATA_KEY));
        assertThat(snapshot).isNotNull();
        assertThat(snapshot.modelName()).isEqualTo("qwen4-max");
        assertThat(snapshot.contextWindow()).isEqualTo(200_000);
        assertThat(snapshot.breakdown().systemTokens()).isGreaterThan(0);
        assertThat(snapshot.breakdown().toolsTokens()).isGreaterThan(0);
        assertThat(snapshot.breakdown().messageTokens()).isGreaterThan(0);
        assertThat(events.get(1).getMetadata()).isNullOrEmpty();
    }

    @Test
    void remainsStatelessAndIsolatedAcrossConcurrentSubscriptions() throws Exception {
        RequestContextMiddleware shared = new RequestContextMiddleware();
        int threads = 16;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<RequestContextSnapshot>> futures = new ArrayList<>(threads);
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    Model model = Mockito.mock(Model.class);
                    when(model.getModelName()).thenReturn("model-" + idx);
                    when(model.getContextWindowSize()).thenReturn(100_000 + idx * 1000);

                    ModelCallInput input = Mockito.mock(ModelCallInput.class);
                    when(input.model()).thenReturn(model);
                    when(input.messages()).thenReturn(List.of(
                            Msg.builder().role(MsgRole.USER).content(TextBlock.builder().text("msg-" + idx).build()).build()));
                    when(input.tools()).thenReturn(List.of());

                    AgentEvent first = shared.onModelCall(
                                    null, null, input, in -> Flux.just(new ModelCallStartEvent("r-" + idx)))
                            .blockFirst();
                    assertThat(first).isNotNull();
                    return RequestContextSnapshot.fromMetadataMap(
                            first.getMetadata().get(RequestContextSnapshot.METADATA_KEY));
                }));
            }
            for (int i = 0; i < threads; i++) {
                RequestContextSnapshot snap = futures.get(i).get();
                assertThat(snap.modelName()).isEqualTo("model-" + i);
                assertThat(snap.contextWindow()).isEqualTo(100_000 + i * 1000);
            }
        }
    }
}
