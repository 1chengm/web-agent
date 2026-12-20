package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.core.model.Model;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.memory.MemoryConfig;

/**
 * Agent 记忆与压缩装配策略枚举：将长期记忆开关、记忆模型槽位选择、Flush 触发器与群聊物理四禁隔离
 * 收敛到策略本身，消除执行器与模式处理器中的布尔分支判断，便于按开闭原则扩展新策略。
 *
 * @author web-agent
 * @since 2026-12-20
 */
public enum AgentMemoryPolicy {

    /**
     * 启用用户级跨模式共享长期记忆（Web / IM 私聊场景）。
     */
    ENABLED {
        @Override
        public void apply(HarnessAgent.Builder builder, ModelFactory modelFactory, WebAgentProperties.Memory memoryProps) {
            Model memoryModel = modelFactory.resolve(ModelSlotEnum.MEMORY).getModel();
            MemoryConfig memoryConfig = MemoryConfig.builder()
                    .model(memoryModel)
                    .flushTrigger(memoryProps.isFlushEnabled()
                            ? MemoryConfig.FlushTrigger.always()
                            : MemoryConfig.FlushTrigger.never())
                    .build();
            builder.memory(memoryConfig);
            applyCompaction(builder, memoryProps);
        }
    },

    /**
     * 物理四禁隔离（IM 群聊场景）：禁用记忆 Hook、记忆工具、工作区上下文与 Transcript。
     */
    DISABLED {
        @Override
        public void apply(HarnessAgent.Builder builder, ModelFactory modelFactory, WebAgentProperties.Memory memoryProps) {
            builder.disableMemoryHooks()
                    .disableMemoryTools()
                    .disableWorkspaceContext()
                    .disableTranscript();
            applyCompaction(builder, memoryProps);
        }
    };

    public abstract void apply(
            HarnessAgent.Builder builder,
            ModelFactory modelFactory,
            WebAgentProperties.Memory memoryProps);

    public boolean isEnabled() {
        return this == ENABLED;
    }

    public static AgentMemoryPolicy fromContext(TurnExecutionContext ctx) {
        return ctx.disableLongTermMemory() ? DISABLED : ENABLED;
    }

    protected static void applyCompaction(HarnessAgent.Builder builder, WebAgentProperties.Memory memoryProps) {
        if (!memoryProps.isCompactionEnabled()) {
            builder.disableCompaction();
        }
    }
}
