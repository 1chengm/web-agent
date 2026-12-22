package com.mcc.webagent.agent.mode;

import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.HarnessAgent;
import lombok.Builder;

import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 单次 {@link HarnessAgentExecutor} 运行配置规格（值对象），由各模式策略处理器构造并交由执行器统一托管运行与缓存。
 *
 * @author mcc
 * @since 2026-11-29
 */
@Builder
public record HarnessRunSpec(
        AgentModeEnum mode,
        String profileKey,
        ModelSlotEnum primaryModelSlot,
        String systemPrompt,
        int maxIters,
        boolean disableLongTermMemory,
        Supplier<Toolkit> toolkitSupplier,
        Consumer<HarnessAgent.Builder> builderCustomizer,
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
                mode, profileKey, primaryModelSlot, systemPrompt, maxIters, false,
                null, null, effectiveUserInput, null, null);
    }
}
