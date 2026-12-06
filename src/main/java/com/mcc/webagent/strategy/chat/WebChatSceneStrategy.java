package com.mcc.webagent.strategy.chat;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.mode.HarnessRunSpec;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Web 工作台纯聊天场景策略：物理剥离构建/Shell/FS/IM 工具，保留用户级跨模式长期记忆与多轮上下文。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Order(30)
@Component
public class WebChatSceneStrategy implements ChatSceneStrategy {

    public static final String PROFILE_KEY = "web";

    @Override
    public String profileKey() {
        return PROFILE_KEY;
    }

    @Override
    public boolean supports(TurnExecutionContext ctx) {
        return ctx != null
                && !ctx.disableLongTermMemory()
                && (ctx.sourceChannel() == null || !ctx.sourceChannel().isImChannel());
    }

    @Override
    public HarnessRunSpec buildRunSpec(TurnExecutionContext ctx) {
        return HarnessRunSpec.simple(
                AgentModeEnum.CHAT,
                PROFILE_KEY,
                ModelSlotEnum.CHAT,
                AgentPromptConstant.CHAT_SYSTEM_PROMPT,
                CHAT_MAX_ITERS,
                ctx.buildPrefixedUserContent());
    }
}
