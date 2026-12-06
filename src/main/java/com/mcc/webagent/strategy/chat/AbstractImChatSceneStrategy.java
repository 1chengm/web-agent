package com.mcc.webagent.strategy.chat;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.mode.HarnessRunSpec;
import com.mcc.webagent.agent.tool.ChannelTaskInspectTool;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import io.agentscope.core.tool.Toolkit;

/**
 * IM 渠道主干对话场景公共基类：复用 L2 只读任务观测工具（{@link ChannelTaskInspectTool}）注册
 * 与当前窗口 {@link ChannelTaskWindowParam} 注入逻辑，子类只需声明场景匹配条件、{@code profileKey} 与系统提示词。
 *
 * @author web-agent
 * @since 2026-12-06
 */
abstract class AbstractImChatSceneStrategy implements ChatSceneStrategy {

    private final ChannelTaskInspectTool channelTaskInspectTool;

    protected AbstractImChatSceneStrategy(ChannelTaskInspectTool channelTaskInspectTool) {
        this.channelTaskInspectTool = channelTaskInspectTool;
    }

    protected abstract String systemPrompt();

    @Override
    public final HarnessRunSpec buildRunSpec(TurnExecutionContext ctx) {
        ChannelTaskWindowParam window = ctx.channelWindow();
        return new HarnessRunSpec(
                AgentModeEnum.CHAT,
                profileKey(),
                ModelSlotEnum.CHAT,
                systemPrompt(),
                CHAT_MAX_ITERS,
                channelTaskInspectTool != null ? this::createImChatToolkit : null,
                ctx.buildPrefixedUserContent(),
                window != null ? rc -> rc.put(ChannelTaskWindowParam.class, window) : null,
                null);
    }

    private Toolkit createImChatToolkit() {
        Toolkit toolkit = new Toolkit();
        toolkit.registerAgentTool(channelTaskInspectTool);
        return toolkit;
    }

    protected static boolean isImChannel(TurnExecutionContext ctx) {
        return ctx != null && ctx.sourceChannel() != null && ctx.sourceChannel().isImChannel();
    }
}
