package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.sandbox.SandboxSlotQuota;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ArtifactManager;
import com.mcc.webagent.service.VisualSelectionService;
import com.mcc.webagent.strategy.sandbox.SandboxProviderExecutor;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class TaskModeHandlerScratchTest {

    @Test
    void taskModeHandlerShouldInjectImOutputRulesOnlyForImChannels() {
        TaskModeHandler handler = new TaskModeHandler(
                new WebAgentProperties(),
                mock(HarnessAgentExecutor.class),
                mock(AgentSkillRepository.class),
                mock(SandboxProviderExecutor.class),
                mock(SandboxSlotQuota.class),
                List.of(),
                mock(VisualSelectionService.class),
                mock(ArtifactManager.class));

        TurnExecutionContext webCtx = TurnExecutionContext.builder()
                .userId(10L).conversationId(20L).turnId(104L).sessionId("task-20")
                .mode(AgentModeEnum.TASK).userContent("画折线图").eventMapper(mock(AgentEventMapper.class)).build();
        TurnExecutionContext qqCtx = TurnExecutionContext.builder()
                .userId(10L).conversationId(20L).turnId(105L).sessionId("task-20")
                .mode(AgentModeEnum.TASK).userContent("画折线图").eventMapper(mock(AgentEventMapper.class))
                .agentUserKey("group:qq_bot:g1").sourceChannel(ChannelTypeEnum.QQ_BOT)
                .sourceScope(ChannelChatScopeEnum.GROUP).disableLongTermMemory(true).build();

        String webPrompt = handler.buildEffectiveUserPrompt(webCtx, "", List.of());
        String qqPrompt = handler.buildEffectiveUserPrompt(qqCtx, "", List.of());

        assertFalse(webPrompt.contains("<im_output_rules>"));
        assertTrue(qqPrompt.contains(AgentPromptConstant.TASK_IM_OUTPUT_GUIDE));
    }
}
