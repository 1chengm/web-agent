package com.mcc.webagent.agent.mode;

import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Toolkit;

import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 单次 {@link HarnessAgentExecutor} 运行配置规格（值对象），由各模式策略处理器构造并交由执行器统一托管运行。
 *
 * @param mode               交互模式枚举
 * @param profileKey         同模式下的运行变体缓存标识（如 {@code default} / {@code web} / {@code im-dm} / {@code im-group}）
 * @param primaryModelSlot   首选模型槽位（缺失时回退 {@link ModelSlotEnum#CHAT}）
 * @param systemPrompt       系统提示词
 * @param maxIters           最大推理迭代轮数
 * @param toolkitSupplier    可选自定义受控工具集构造器（仅首次初始化对应变体 Agent 时调用）
 * @param effectiveUserInput 实际发往模型的当轮用户输入（可包含画布状态/点选上下文，为空时回退 {@code ctx.userContent()}）
 * @param contextCustomizer  可选 {@link RuntimeContext} 扩展注入器（如 {@code TurnBuildContext} / {@code TurnPptContext} / {@code ChannelTaskWindowParam}）
 * @param extraInterruptHook 可选额外中断回调（如级联中断 Sub-Agent）
 * @author mcc
 * @since 2026-11-29
 */
public record HarnessRunSpec(
        AgentModeEnum mode,
        String profileKey,
        ModelSlotEnum primaryModelSlot,
        String systemPrompt,
        int maxIters,
        Supplier<Toolkit> toolkitSupplier,
        String effectiveUserInput,
        Consumer<RuntimeContext> contextCustomizer,
        Runnable extraInterruptHook) {

    public static final String DEFAULT_PROFILE = "default";

    public HarnessRunSpec {
        profileKey = (profileKey == null || profileKey.isBlank()) ? DEFAULT_PROFILE : profileKey.trim();
    }

    public String agentId() {
        return mode.getAgentId();
    }

    public static HarnessRunSpec simple(
            AgentModeEnum mode,
            ModelSlotEnum primaryModelSlot,
            String systemPrompt,
            int maxIters,
            String effectiveUserInput) {
        return simple(mode, DEFAULT_PROFILE, primaryModelSlot, systemPrompt, maxIters, effectiveUserInput);
    }

    public static HarnessRunSpec simple(
            AgentModeEnum mode,
            String profileKey,
            ModelSlotEnum primaryModelSlot,
            String systemPrompt,
            int maxIters,
            String effectiveUserInput) {
        return new HarnessRunSpec(
                mode, profileKey, primaryModelSlot, systemPrompt, maxIters, null, effectiveUserInput, null, null);
    }
}
