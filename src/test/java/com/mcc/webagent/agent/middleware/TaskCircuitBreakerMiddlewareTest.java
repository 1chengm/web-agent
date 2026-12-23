package com.mcc.webagent.agent.middleware;

import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.common.enums.EventSourceEnum;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ToolResultState;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * {@link TaskCircuitBreakerMiddleware} 单元测试：
 * 验证 {@code execute} 工具返回 {@code ToolResultState.SUCCESS} 但文本包含非 0 退出码、HTTP 502 或超时异常时仍触发连续熔断，
 * 且正常 {@code Exit code: 0} 会清零连续失败计数。
 *
 * @author web-agent
 * @since 2026-12-23
 */
class TaskCircuitBreakerMiddlewareTest {

    @Test
    void detectsTextLevelExecuteFailuresEvenWhenToolStateIsSuccess() {
        assertThat(TaskCircuitBreakerMiddleware.isExecuteTextFailure("Exit code: 1\n\nModuleNotFoundError")).isTrue();
        assertThat(TaskCircuitBreakerMiddleware.isExecuteTextFailure("Exit code: 124\n\nTimeout")).isTrue();
        assertThat(TaskCircuitBreakerMiddleware.isExecuteTextFailure("AgentRun MCP process_exec_cmd error: HTTP 502: Bad Gateway")).isTrue();
        assertThat(TaskCircuitBreakerMiddleware.isExecuteTextFailure("Timeout on blocking read for 60000000000 NANOSECONDS")).isTrue();
        assertThat(TaskCircuitBreakerMiddleware.isExecuteTextFailure("Exit code: 0\n\nall good")).isFalse();
        assertThat(TaskCircuitBreakerMiddleware.isExecuteTextFailure("")).isFalse();
    }

    @Test
    void tripsCircuitBreakerAfterFiveIdenticalExecuteGatewayErrors() {
        TaskCircuitBreakerMiddleware middleware = new TaskCircuitBreakerMiddleware(EventSourceEnum.MAIN);
        AgentEventMapper mapper = mock(AgentEventMapper.class);
        RuntimeContext rc = RuntimeContext.builder().userId("1").sessionId("task-1").build();
        rc.put(AgentEventMapper.class, mapper);

        String gatewayErr = "Exit code: -1\n\nAgentRun MCP process_exec_cmd error: HTTP 502: Bad Gateway";
        for (int i = 1; i <= 4; i++) {
            String callId = "call-" + i;
            assertThatCode(() -> middleware.onActing(
                    null, rc, null,
                    in -> Flux.just(
                            new ToolResultTextDeltaEvent("r1", callId, "execute", gatewayErr),
                            new ToolResultEndEvent("r1", callId, "execute", ToolResultState.SUCCESS)))
                    .blockLast()).doesNotThrowAnyException();
        }

        assertThatThrownBy(() -> middleware.onActing(
                null, rc, null,
                in -> Flux.just(
                        new ToolResultTextDeltaEvent("r1", "call-5", "execute", gatewayErr),
                        new ToolResultEndEvent("r1", "call-5", "execute", ToolResultState.SUCCESS)))
                .blockLast())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("任务循环熔断触发");
        verify(mapper).emitStatus(eq(EventSourceEnum.MAIN), contains("熔断"));
    }

    @Test
    void resetsErrorStreakWhenExecuteReturnsZeroExitCode() {
        TaskCircuitBreakerMiddleware middleware = new TaskCircuitBreakerMiddleware(EventSourceEnum.MAIN);
        RuntimeContext rc = RuntimeContext.builder().userId("1").sessionId("task-2").build();

        String err = "Exit code: 1\n\ncommand failed";
        for (int i = 1; i <= 4; i++) {
            String callId = "fail-" + i;
            middleware.onActing(null, rc, null, in -> Flux.just(
                    new ToolResultTextDeltaEvent("r1", callId, "execute", err),
                    new ToolResultEndEvent("r1", callId, "execute", ToolResultState.SUCCESS))).blockLast();
        }

        middleware.onActing(null, rc, null, in -> Flux.just(
                new ToolResultTextDeltaEvent("r1", "ok-1", "execute", "Exit code: 0\n\nok"),
                new ToolResultEndEvent("r1", "ok-1", "execute", ToolResultState.SUCCESS))).blockLast();

        assertThatCode(() -> middleware.onActing(null, rc, null, in -> Flux.just(
                new ToolResultTextDeltaEvent("r1", "fail-5", "execute", err),
                new ToolResultEndEvent("r1", "fail-5", "execute", ToolResultState.SUCCESS))).blockLast())
                .doesNotThrowAnyException();
    }

    @Test
    void normalizesDynamicRequestIdObjectHashAndUuidInFingerprint() {
        String err1 = "Failed to send message: AggregateResponseEvent[responseInfo=jdk.internal.net.http.ResponseInfoImpl@3684c1, "
                + "data={\"RequestId\":\"1-6b2acbc9-15947798-21763f6b2a7a\",\"Code\":\"AccessDenied\",\"Message\":\"Current user is in debt.\"}]";
        String err2 = "Failed to send message: AggregateResponseEvent[responseInfo=jdk.internal.net.http.ResponseInfoImpl@42a4e1b3, "
                + "data={\"RequestId\":\"1-6b2acc9e-15de7a20-e387efc2a133\",\"Code\":\"AccessDenied\",\"Message\":\"Current user is in debt.\"}]";

        String fp1 = TaskCircuitBreakerMiddleware.normalizeFingerprint("execute", err1);
        String fp2 = TaskCircuitBreakerMiddleware.normalizeFingerprint("execute", err2);
        assertThat(fp1).isEqualTo(fp2);
        assertThat(TaskCircuitBreakerMiddleware.isFatalPlatformFailure(err1)).isTrue();
        assertThat(TaskCircuitBreakerMiddleware.isFatalPlatformFailure("Exit code: -1\nHTTP 502: Bad Gateway")).isFalse();
    }

    @Test
    void tripsFastOnTwoFatalPlatformErrorsEvenWhenHostWebFetchSucceedsInBetween() {
        TaskCircuitBreakerMiddleware middleware = new TaskCircuitBreakerMiddleware(EventSourceEnum.MAIN);
        AgentEventMapper mapper = mock(AgentEventMapper.class);
        RuntimeContext rc = RuntimeContext.builder().userId("1").sessionId("task-debt").build();
        rc.put(AgentEventMapper.class, mapper);

        String debt1 = "Exit code: -1\n\nInternal sandbox error: Failed to send message: "
                + "AggregateResponseEvent[responseInfo=jdk.internal.net.http.ResponseInfoImpl@3684c1, "
                + "data={\"RequestId\":\"1-aaa\",\"Code\":\"AccessDenied\",\"Message\":\"Current user is in debt.\"}]";
        String debt2 = "Exit code: -1\n\nInternal sandbox error: Failed to send message: "
                + "AggregateResponseEvent[responseInfo=jdk.internal.net.http.ResponseInfoImpl@99ab12, "
                + "data={\"RequestId\":\"1-bbb\",\"Code\":\"AccessDenied\",\"Message\":\"Current user is in debt.\"}]";

        assertThatCode(() -> middleware.onActing(null, rc, null, in -> Flux.just(
                new ToolResultTextDeltaEvent("r1", "c1", "execute", debt1),
                new ToolResultEndEvent("r1", "c1", "execute", ToolResultState.SUCCESS))).blockLast())
                .doesNotThrowAnyException();

        // 宿主机 web_fetch 成功不应清零云沙箱平台致命错误计数
        assertThatCode(() -> middleware.onActing(null, rc, null, in -> Flux.just(
                new ToolResultTextDeltaEvent("r1", "c2", "web_fetch", "URL: https://example.com\n\nhello"),
                new ToolResultEndEvent("r1", "c2", "web_fetch", ToolResultState.SUCCESS))).blockLast())
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> middleware.onActing(null, rc, null, in -> Flux.just(
                new ToolResultTextDeltaEvent("r1", "c3", "execute", debt2),
                new ToolResultEndEvent("r1", "c3", "execute", ToolResultState.SUCCESS))).blockLast())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("沙箱平台不可恢复错误熔断触发");
        verify(mapper).emitStatus(eq(EventSourceEnum.MAIN), contains("熔断"));
    }

    @Test
    void isolatesErrorStreaksByToolNameSoWebFetchSuccessDoesNotResetExecuteStreak() {
        TaskCircuitBreakerMiddleware middleware = new TaskCircuitBreakerMiddleware(EventSourceEnum.MAIN);
        RuntimeContext rc = RuntimeContext.builder().userId("1").sessionId("task-interleave").build();

        String gatewayErr = "Exit code: -1\n\nAgentRun MCP process_exec_cmd error: HTTP 502: Bad Gateway";
        for (int i = 1; i <= 4; i++) {
            String execId = "exec-" + i;
            String fetchId = "fetch-" + i;
            middleware.onActing(null, rc, null, in -> Flux.just(
                    new ToolResultTextDeltaEvent("r1", execId, "execute", gatewayErr),
                    new ToolResultEndEvent("r1", execId, "execute", ToolResultState.SUCCESS))).blockLast();
            middleware.onActing(null, rc, null, in -> Flux.just(
                    new ToolResultTextDeltaEvent("r1", fetchId, "web_fetch", "ok"),
                    new ToolResultEndEvent("r1", fetchId, "web_fetch", ToolResultState.SUCCESS))).blockLast();
        }

        assertThatThrownBy(() -> middleware.onActing(null, rc, null, in -> Flux.just(
                new ToolResultTextDeltaEvent("r1", "exec-5", "execute", gatewayErr),
                new ToolResultEndEvent("r1", "exec-5", "execute", ToolResultState.SUCCESS))).blockLast())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("任务循环熔断触发");
    }
}
