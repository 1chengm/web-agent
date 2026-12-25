package com.mcc.webagent.agent.middleware;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.state.AgentState;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * KV-Cache 零破坏的 Task 运行时预算感知与碎命令收敛守卫中间件（{@code order = -20}，紧随驱逐中间件之后执行）：
 * <ul>
 *   <li>严格遵循 <b>Append-Only</b> 原则：绝不改写 System Prompt、工具列表或任何历史消息；</li>
 *   <li>仅在首次命中绝对步数里程碑（第 20 / 35 / 65 步）或连续 3 次 {@code <1.5s} 碎 {@code execute} 时，
 *       将一行 {@code <system-reminder>} 一次性追加至最新 {@link ToolResultBlock} 末尾，并同步写回 {@link AgentState#contextMutable()}；</li>
 *   <li>后续轮次绝不回改或删除该尾注，100% 保护前缀 KV-Cache 命中率。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-26
 */
public class TaskBudgetGuardMiddleware implements MiddlewareBase {

    public static final int ORDER = -20;
    public static final int DEFAULT_MAX_ITERS = 80;
    static final int MILESTONE_PLAN_TO_BUILD = 20;
    static final int MILESTONE_CONVERGE = 35;
    static final int MILESTONE_FINAL_MARGIN = 15;
    static final long MICRO_EXECUTE_THRESHOLD_MS = 1_500L;
    static final int MICRO_EXECUTE_STREAK_TRIGGER = 3;
    static final int MICRO_EXECUTE_COOLDOWN_ITERS = 6;

    static final String REMINDER_APPLIED_METADATA_KEY = "budget_reminder_applied";
    private static final String EXECUTE_TOOL_NAME = "execute";
    private static final String RUN_CODE_TOOL_NAME = "run_code";

    private final int maxIters;

    public TaskBudgetGuardMiddleware(int maxIters) {
        this.maxIters = maxIters > 0 ? maxIters : DEFAULT_MAX_ITERS;
    }

    @Override
    public int order() {
        return ORDER;
    }

    @Override
    public Flux<AgentEvent> onActing(
            Agent agent,
            RuntimeContext ctx,
            ActingInput input,
            Function<ActingInput, Flux<AgentEvent>> next) {
        BudgetState state = resolveState(ctx);
        long batchStartNanos = System.nanoTime();
        return next.apply(input).doOnNext(event -> {
            if (event instanceof ToolResultEndEvent tre && tre.getToolCallName() != null) {
                recordToolExecution(state, tre, batchStartNanos);
            }
        });
    }

    @Override
    public Flux<AgentEvent> onReasoning(
            Agent agent,
            RuntimeContext ctx,
            ReasoningInput input,
            Function<ReasoningInput, Flux<AgentEvent>> next) {
        BudgetState state = resolveState(ctx);
        int iter = state.reasoningIters.incrementAndGet();

        List<Msg> messages = input != null ? input.messages() : null;
        if (messages == null || messages.isEmpty()) {
            return next.apply(input);
        }

        int lastIdx = messages.size() - 1;
        Msg lastMsg = messages.get(lastIdx);
        if (!isEligibleToolResultMessage(lastMsg)) {
            return next.apply(input);
        }

        String reminder = resolveReminder(state, iter);
        if (reminder == null) {
            return next.apply(input);
        }

        Msg updatedLast = appendReminderToLastToolResult(lastMsg, reminder);
        if (updatedLast == lastMsg) {
            return next.apply(input);
        }

        // 与 ToolResultEvictionMiddleware 保持完全一致：同步持久化最新尾注到 AgentState，确保后续轮次前缀字节级不变
        AgentState agentState = ctx != null ? RuntimeContext.resolveAgentState(ctx, agent) : null;
        if (agentState != null) {
            List<Msg> stateMessages = agentState.contextMutable();
            if (stateMessages != null && !stateMessages.isEmpty()) {
                int stateLastIdx = stateMessages.size() - 1;
                Msg stateLast = stateMessages.get(stateLastIdx);
                if (isEligibleToolResultMessage(stateLast)
                        && (stateLast == lastMsg
                                || (lastMsg.getId() != null && lastMsg.getId().equals(stateLast.getId())))) {
                    stateMessages.set(stateLastIdx, updatedLast);
                }
            }
        }

        List<Msg> updatedMessages = new ArrayList<>(messages);
        updatedMessages.set(lastIdx, updatedLast);
        return next.apply(new ReasoningInput(updatedMessages, input.tools(), input.options()));
    }

    private void recordToolExecution(BudgetState state, ToolResultEndEvent tre, long batchStartNanos) {
        String toolName = tre.getToolCallName().trim().toLowerCase(Locale.ROOT);
        long elapsedMs = (System.nanoTime() - batchStartNanos) / 1_000_000L;

        if (RUN_CODE_TOOL_NAME.equals(toolName)) {
            state.fastExecuteStreak.set(0);
            state.pendingMicroExecuteHint = false;
            return;
        }
        if (EXECUTE_TOOL_NAME.equals(toolName)) {
            if (tre.getState() == ToolResultState.SUCCESS && elapsedMs < MICRO_EXECUTE_THRESHOLD_MS) {
                int streak = state.fastExecuteStreak.incrementAndGet();
                if (streak >= MICRO_EXECUTE_STREAK_TRIGGER) {
                    state.pendingMicroExecuteHint = true;
                }
            } else {
                state.fastExecuteStreak.set(0);
            }
        }
    }

    private String resolveReminder(BudgetState state, int iter) {
        // 已完成的工具轮次约等于 iter - 1（第 1 次 onReasoning 为首轮用户输入，尚未执行工具）
        int completedSteps = Math.max(1, iter - 1);
        int finalMilestone = Math.max(MILESTONE_CONVERGE + 10, maxIters - MILESTONE_FINAL_MARGIN);

        if (completedSteps >= finalMilestone && !state.firedMilestones.containsKey(finalMilestone)) {
            state.firedMilestones.put(finalMilestone, Boolean.TRUE);
            state.pendingMicroExecuteHint = false;
            return "已执行 " + completedSteps + "/" + maxIters
                    + " 步，接近步数上限：请立即停止探索或样式微调，直接调用 publish_workspace_files / stage_web_preview 交付当前最佳可用版本并简明汇报。";
        }
        if (completedSteps >= MILESTONE_CONVERGE && !state.firedMilestones.containsKey(MILESTONE_CONVERGE)) {
            state.firedMilestones.put(MILESTONE_CONVERGE, Boolean.TRUE);
            state.pendingMicroExecuteHint = false;
            return "已执行 " + completedSteps + "/" + maxIters
                    + " 步：若初版产物已就绪，请用 1 次 run_code 完成最终核验后立即交付，禁止继续做非关键排版或细节返工。";
        }
        if (completedSteps >= MILESTONE_PLAN_TO_BUILD && !state.firedMilestones.containsKey(MILESTONE_PLAN_TO_BUILD)) {
            state.firedMilestones.put(MILESTONE_PLAN_TO_BUILD, Boolean.TRUE);
            state.pendingMicroExecuteHint = false;
            return "已执行 " + completedSteps + "/" + maxIters
                    + " 步：请收敛零碎探测，优先用 run_code 合并后续处理并推进核心产物生成。";
        }
        if (state.pendingMicroExecuteHint
                && (completedSteps - state.lastMicroHintStep) >= MICRO_EXECUTE_COOLDOWN_ITERS) {
            state.pendingMicroExecuteHint = false;
            state.fastExecuteStreak.set(0);
            state.lastMicroHintStep = completedSteps;
            return "检测到连续多次极短 execute 命令探测：请将后续多步探查、解析、转换或校验合并为 1 次 run_code（TypeScript/JS）脚本执行，减少模型往返耗时。";
        }
        return null;
    }

    private static boolean isEligibleToolResultMessage(Msg msg) {
        if (msg == null || !msg.hasContentBlocks(ToolResultBlock.class)) {
            return false;
        }
        Map<String, Object> metadata = msg.getMetadata();
        return metadata == null || !Boolean.TRUE.equals(metadata.get(REMINDER_APPLIED_METADATA_KEY));
    }

    static Msg appendReminderToLastToolResult(Msg msg, String reminderText) {
        List<ContentBlock> blocks = msg.getContent();
        if (blocks == null || blocks.isEmpty()) {
            return msg;
        }
        int targetIdx = -1;
        for (int i = blocks.size() - 1; i >= 0; i--) {
            if (blocks.get(i) instanceof ToolResultBlock) {
                targetIdx = i;
                break;
            }
        }
        if (targetIdx < 0) {
            return msg;
        }

        ToolResultBlock original = (ToolResultBlock) blocks.get(targetIdx);
        String wrappedReminder = "\n\n<system-reminder>" + reminderText + "</system-reminder>";
        List<ContentBlock> nextOutputs = new ArrayList<>(
                original.getOutput() != null ? original.getOutput() : List.of());
        if (!nextOutputs.isEmpty() && nextOutputs.get(nextOutputs.size() - 1) instanceof TextBlock lastText) {
            String base = lastText.getText() != null ? lastText.getText() : "";
            nextOutputs.set(nextOutputs.size() - 1, TextBlock.builder().text(base + wrappedReminder).build());
        } else {
            nextOutputs.add(TextBlock.builder().text(wrappedReminder.trim()).build());
        }

        ToolResultBlock updatedBlock = new ToolResultBlock(
                original.getId(),
                original.getName(),
                nextOutputs,
                original.getMetadata(),
                original.getState());

        List<ContentBlock> updatedBlocks = new ArrayList<>(blocks);
        updatedBlocks.set(targetIdx, updatedBlock);

        Map<String, Object> nextMeta = new LinkedHashMap<>();
        if (msg.getMetadata() != null) {
            nextMeta.putAll(msg.getMetadata());
        }
        nextMeta.put(REMINDER_APPLIED_METADATA_KEY, Boolean.TRUE);
        return msg.withContent(updatedBlocks).withMetadata(nextMeta);
    }

    private static BudgetState resolveState(RuntimeContext ctx) {
        if (ctx == null) {
            return new BudgetState();
        }
        BudgetState existing = ctx.get(BudgetState.class);
        if (existing != null) {
            return existing;
        }
        BudgetState created = new BudgetState();
        ctx.put(BudgetState.class, created);
        return created;
    }

    private static final class BudgetState {
        private final AtomicInteger reasoningIters = new AtomicInteger(0);
        private final AtomicInteger fastExecuteStreak = new AtomicInteger(0);
        private final Map<Integer, Boolean> firedMilestones = new ConcurrentHashMap<>(4);
        private volatile boolean pendingMicroExecuteHint = false;
        private volatile int lastMicroHintStep = -MICRO_EXECUTE_COOLDOWN_ITERS;
    }
}
