package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.context.TurnExecutionHandle;
import com.mcc.webagent.agent.tool.ChannelTaskInspectTool;
import com.mcc.webagent.agent.tool.RenderInteractiveWidgetTool;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import io.agentscope.core.tool.Toolkit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 纯聊天模式（{@code chat}）处理器：
 * 内聚处理 Web / IM 私聊 / IM 群聊三类场景的 {@link HarnessRunSpec} 组装（提示词、{@code profileKey} 缓存变体、
 * 群聊长期记忆隔离、Web 端轻量交互式组件工具与 IM 专属 L2 只读任务观测工具按渠道物理隔离挂载），
 * 再交由 {@link HarnessAgentExecutor} 统一缓存与执行。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
@RequiredArgsConstructor
public class ChatModeHandler implements AgentModeHandler {

    public static final String PROFILE_WEB = "web";
    public static final String PROFILE_WEB_EPHEMERAL = "web-ephemeral";
    public static final String PROFILE_IM_DM = "im-dm";
    public static final String PROFILE_IM_GROUP = "im-group";

    private static final int CHAT_MAX_ITERS = 4;

    private final HarnessAgentExecutor harnessExecutor;
    private final ChannelTaskInspectTool channelTaskInspectTool;
    private final RenderInteractiveWidgetTool renderInteractiveWidgetTool;

    @Override
    public AgentModeEnum mode() {
        return AgentModeEnum.CHAT;
    }

    @Override
    public void execute(TurnExecutionContext ctx, Consumer<TurnExecutionHandle> onHandleReady) {
        harnessExecutor.execute(ctx, buildRunSpec(ctx), onHandleReady);
    }

    /**
     * 按渠道与记忆隔离标志组装本轮纯聊天 {@link HarnessRunSpec}。
     */
    HarnessRunSpec buildRunSpec(TurnExecutionContext ctx) {
        boolean isIm = ctx != null && ctx.sourceChannel() != null && ctx.sourceChannel().isImChannel();
        boolean disableLtm = ctx != null && ctx.disableLongTermMemory();

        String profileKey;
        String systemPrompt;
        if (isIm && disableLtm) {
            profileKey = PROFILE_IM_GROUP;
            systemPrompt = AgentPromptConstant.CHAT_GROUP_SYSTEM_PROMPT;
        } else if (isIm) {
            profileKey = PROFILE_IM_DM;
            systemPrompt = AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT;
        } else {
            profileKey = disableLtm ? PROFILE_WEB_EPHEMERAL : PROFILE_WEB;
            systemPrompt = AgentPromptConstant.CHAT_SYSTEM_PROMPT;
        }

        ChannelTaskWindowParam window = isIm ? ctx.channelWindow() : null;
        Supplier<Toolkit> toolkitSupplier;
        if (isIm) {
            toolkitSupplier = channelTaskInspectTool != null ? this::createImChatToolkit : null;
        } else {
            toolkitSupplier = renderInteractiveWidgetTool != null ? this::createWebChatToolkit : null;
        }

        return HarnessRunSpec.builder()
                .mode(AgentModeEnum.CHAT)
                .profileKey(profileKey)
                .primaryModelSlot(ModelSlotEnum.CHAT)
                .systemPrompt(systemPrompt)
                .maxIters(CHAT_MAX_ITERS)
                .disableLongTermMemory(disableLtm)
                .toolkitSupplier(toolkitSupplier)
                .effectiveUserInput(ctx != null ? ctx.buildPrefixedUserContent() : "")
                .contextCustomizer(window != null ? rc -> rc.put(ChannelTaskWindowParam.class, window) : null)
                .build();
    }

    private Toolkit createImChatToolkit() {
        Toolkit toolkit = new Toolkit();
        toolkit.registerAgentTool(channelTaskInspectTool);
        return toolkit;
    }

    private Toolkit createWebChatToolkit() {
        Toolkit toolkit = new Toolkit();
        toolkit.registerAgentTool(renderInteractiveWidgetTool);
        return toolkit;
    }
}
