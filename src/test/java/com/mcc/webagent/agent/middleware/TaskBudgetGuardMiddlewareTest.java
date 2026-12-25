package com.mcc.webagent.agent.middleware;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.middleware.ReasoningInput;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link TaskBudgetGuardMiddleware} 单元测试：
 * 验证 Append-Only 里程碑尾注（20 / 35 / 65 步）、连续 3 次极短 {@code execute} 纠偏、
 * 不改写历史消息前缀及重复幂等保护。
 *
 * @author web-agent
 * @since 2026-12-26
 */
class TaskBudgetGuardMiddlewareTest {

    private static Msg toolResultMsg(String callId, String toolName, String text) {
        return Msg.builder()
                .role(MsgRole.TOOL)
                .content(List.of(ToolResultBlock.of(callId, toolName, TextBlock.builder().text(text).build())))
                .build();
    }

    private static String extractToolText(Msg msg) {
        ToolResultBlock trb = msg.getFirstContentBlock(ToolResultBlock.class);
        return trb != null && trb.getOutput() != null && !trb.getOutput().isEmpty()
                ? ((TextBlock) trb.getOutput().get(0)).getText()
                : "";
    }

    @Test
    void appendsOneShotRemindersAtMilestones20And35And65WithoutMutatingHistory() {
        TaskBudgetGuardMiddleware middleware = new TaskBudgetGuardMiddleware(80);
        assertThat(middleware.order()).isEqualTo(TaskBudgetGuardMiddleware.ORDER);

        RuntimeContext rc = RuntimeContext.builder().userId("1").sessionId("budget-1").build();
        List<Msg> history = new ArrayList<>();
        history.add(Msg.builder().role(MsgRole.USER).textContent("生成综合报告").build());

        // 第 1 次 onReasoning（用户输入，无 ToolResult）
        AtomicReference<ReasoningInput> captured = new AtomicReference<>();
        middleware.onReasoning(null, rc, new ReasoningInput(List.copyOf(history), List.of(), null), in -> {
            captured.set(in);
            return Flux.empty();
        }).blockLast();
        assertThat(captured.get().messages()).hasSize(1);

        // 模拟第 1..66 步工具返回
        for (int step = 1; step <= 66; step++) {
            Msg latest = toolResultMsg("c-" + step, "run_code", "step-" + step + "-ok");
            history.add(latest);

            middleware.onReasoning(null, rc, new ReasoningInput(List.copyOf(history), List.of(), null), in -> {
                captured.set(in);
                return Flux.empty();
            }).blockLast();

            List<Msg> sent = captured.get().messages();
            // 同步落回历史以模拟 AgentState.contextMutable() 持久化
            history.set(history.size() - 1, sent.get(sent.size() - 1));

            // 历史前序消息从未被改写
            assertThat(sent.get(0).getTextContent()).isEqualTo("生成综合报告");
            String lastText = extractToolText(sent.get(sent.size() - 1));
            if (step == 20) {
                assertThat(lastText).contains("<system-reminder>").contains("已执行 20/80 步");
            } else if (step == 35) {
                assertThat(lastText).contains("<system-reminder>").contains("已执行 35/80 步");
            } else if (step == 65) {
                assertThat(lastText).contains("<system-reminder>").contains("已执行 65/80 步");
            } else {
                assertThat(lastText).doesNotContain("<system-reminder>");
            }
        }
    }

    @Test
    void nudgesToRunCodeAfterThreeConsecutiveFastExecuteCallsAndResetsOnRunCode() {
        TaskBudgetGuardMiddleware middleware = new TaskBudgetGuardMiddleware(80);
        RuntimeContext rc = RuntimeContext.builder().userId("1").sessionId("budget-micro").build();

        // 首轮用户输入
        middleware.onReasoning(null, rc,
                new ReasoningInput(List.of(Msg.builder().role(MsgRole.USER).textContent("任务").build()), List.of(), null),
                in -> Flux.empty()).blockLast();

        AtomicReference<ReasoningInput> captured = new AtomicReference<>();
        for (int i = 1; i <= 3; i++) {
            String callId = "exec-" + i;
            middleware.onActing(null, rc, null, in -> Flux.just(
                    new ToolResultEndEvent("r1", callId, "execute", ToolResultState.SUCCESS))).blockLast();

            Msg msg = toolResultMsg(callId, "execute", "ok-" + i);
            middleware.onReasoning(null, rc, new ReasoningInput(List.of(msg), List.of(), null), in -> {
                captured.set(in);
                return Flux.empty();
            }).blockLast();

            String text = extractToolText(captured.get().messages().get(0));
            if (i < 3) {
                assertThat(text).doesNotContain("<system-reminder>");
            } else {
                assertThat(text).contains("<system-reminder>").contains("run_code");
            }
        }

        // 执行一次 run_code 后清零碎 execute 计数，随后再执行 2 次快 execute 不应再次触发
        middleware.onActing(null, rc, null, in -> Flux.just(
                new ToolResultEndEvent("r1", "rc-1", "run_code", ToolResultState.SUCCESS))).blockLast();
        for (int i = 4; i <= 5; i++) {
            String callId = "exec-" + i;
            middleware.onActing(null, rc, null, in -> Flux.just(
                    new ToolResultEndEvent("r1", callId, "execute", ToolResultState.SUCCESS))).blockLast();
            Msg msg = toolResultMsg(callId, "execute", "ok-" + i);
            middleware.onReasoning(null, rc, new ReasoningInput(List.of(msg), List.of(), null), in -> {
                captured.set(in);
                return Flux.empty();
            }).blockLast();
            assertThat(extractToolText(captured.get().messages().get(0))).doesNotContain("<system-reminder>");
        }
    }
}
