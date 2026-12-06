package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.context.TurnExecutionHandle;
import com.mcc.webagent.agent.tool.ChannelTaskInspectTool;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import io.agentscope.core.tool.Toolkit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.function.Consumer;

/**
 * 纯聊天模式（{@code chat}）策略处理器：
 * <ul>
 *   <li>Web 工作台：物理剥离构建/Shell/FS 工具，仅保留用户级跨模式长期记忆与多轮上下文；</li>
 *   <li>IM 主干窗口（私聊/群聊）：额外注册纯只读 {@link ChannelTaskInspectTool}，允许按需深查当前窗口内分支任务详情，严禁跨窗口访问。</li>
 * </ul>
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
@RequiredArgsConstructor
public class ChatModeHandler implements AgentModeHandler {

    private static final int CHAT_MAX_ITERS = 12;

    private final HarnessAgentExecutor harnessExecutor;
    private final ChannelTaskInspectTool channelTaskInspectTool;

    @Override
    public AgentModeEnum mode() {
        return AgentModeEnum.CHAT;
    }

    @Override
    public void execute(TurnExecutionContext ctx, Consumer<TurnExecutionHandle> onHandleReady) {
        String systemPrompt = resolveSystemPrompt(ctx);
        String userInput = ctx.buildPrefixedUserContent();
        boolean isIm = ctx.sourceChannel() != null && ctx.sourceChannel().isImChannel();

        HarnessRunSpec spec;
        if (isIm && channelTaskInspectTool != null) {
            ChannelTaskWindowParam window = ctx.channelWindow();
            spec = new HarnessRunSpec(
                    mode(),
                    primaryModelSlot(),
                    systemPrompt,
                    CHAT_MAX_ITERS,
                    this::createImChatToolkit,
                    userInput,
                    window != null ? rc -> rc.put(ChannelTaskWindowParam.class, window) : null,
                    null);
        } else {
            spec = HarnessRunSpec.simple(
                    mode(),
                    primaryModelSlot(),
                    systemPrompt,
                    CHAT_MAX_ITERS,
                    userInput);
        }
        harnessExecutor.execute(ctx, spec, onHandleReady);
    }

    private Toolkit createImChatToolkit() {
        Toolkit toolkit = new Toolkit();
        toolkit.registerAgentTool(channelTaskInspectTool);
        return toolkit;
    }

    static String resolveSystemPrompt(TurnExecutionContext ctx) {
        if (ctx.disableLongTermMemory()) {
            return AgentPromptConstant.CHAT_GROUP_SYSTEM_PROMPT;
        }
        if (ctx.sourceChannel() != null && ctx.sourceChannel().isImChannel()) {
            return AgentPromptConstant.CHAT_IM_DM_SYSTEM_PROMPT;
        }
        return AgentPromptConstant.CHAT_SYSTEM_PROMPT;
    }

    @Override
    public void evictStateCache(Long userId, String sessionId) {
        harnessExecutor.evictStateCache(mode(), userId, sessionId);
    }

    @Override
    public void evictStateCache(String agentUserKey, String sessionId) {
        harnessExecutor.evictStateCache(mode(), agentUserKey, sessionId);
    }
}
