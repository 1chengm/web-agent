package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.sandbox.LazyTaskSandboxSession;
import com.mcc.webagent.agent.sandbox.SandboxSpecFactory;
import com.mcc.webagent.agent.sandbox.UserSandboxLock;
import com.mcc.webagent.agent.tool.TaskAgentToolFactory;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ArtifactManager;
import com.mcc.webagent.service.VisualSelectionService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.harness.agent.DistributedStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class TaskModeHandlerScratchTest {

    @Test
    void lazySandboxSessionShouldIsolatePerTurnScratchDirAndAutoCleanOnClose(@TempDir Path tempDir) throws Exception {
        WebAgentProperties props = new WebAgentProperties();
        props.getSkill().setCacheRootDir(tempDir.toString());

        TurnExecutionContext ctx1 = TurnExecutionContext.builder()
                .userId(10L).conversationId(20L).turnId(101L).sessionId("task-20")
                .mode(AgentModeEnum.TASK).userContent("hi").eventMapper(mock(AgentEventMapper.class)).build();
        TurnExecutionContext ctx2 = TurnExecutionContext.builder()
                .userId(10L).conversationId(20L).turnId(102L).sessionId("task-20")
                .mode(AgentModeEnum.TASK).userContent("hi2").eventMapper(mock(AgentEventMapper.class)).build();

        Path dir1;
        Path dir2;
        try (LazyTaskSandboxSession s1 = new LazyTaskSandboxSession(
                ctx1, props, mock(SandboxSpecFactory.class), mock(UserSandboxLock.class),
                mock(DistributedStore.class), mock(ArtifactManager.class));
             LazyTaskSandboxSession s2 = new LazyTaskSandboxSession(
                     ctx2, props, mock(SandboxSpecFactory.class), mock(UserSandboxLock.class),
                     mock(DistributedStore.class), mock(ArtifactManager.class))) {
            dir1 = s1.hostWorkspaceScratch();
            dir2 = s2.hostWorkspaceScratch();
            assertNotEquals(dir1, dir2);
            assertTrue(Files.isDirectory(dir1));
            assertTrue(Files.isDirectory(dir2));
            Files.writeString(dir1.resolve("test.txt"), "hi");
        }

        assertFalse(Files.exists(dir1));
        assertFalse(Files.exists(dir2));
    }

    @Test
    void lazySandboxFilesystemExistsShouldNotStartContainerAtBuildTime(@TempDir Path tempDir) {
        WebAgentProperties props = new WebAgentProperties();
        props.getSkill().setCacheRootDir(tempDir.toString());
        UserSandboxLock lock = mock(UserSandboxLock.class);
        TurnExecutionContext ctx = TurnExecutionContext.builder()
                .userId(10L).conversationId(20L).turnId(103L).sessionId("task-20")
                .mode(AgentModeEnum.TASK).userContent("hi").eventMapper(mock(AgentEventMapper.class)).build();

        try (LazyTaskSandboxSession session = new LazyTaskSandboxSession(
                ctx, props, mock(SandboxSpecFactory.class), lock,
                mock(DistributedStore.class), mock(ArtifactManager.class))) {
            assertFalse(session.filesystem().exists(RuntimeContext.empty(), "AGENTS.md"));
            assertFalse(session.isStarted());
            verifyNoInteractions(lock);
        }
    }

    @Test
    void taskModeHandlerShouldInjectImOutputRulesOnlyForImChannels() {
        TaskModeHandler handler = new TaskModeHandler(
                new WebAgentProperties(),
                mock(HarnessAgentExecutor.class),
                mock(AgentSkillRepository.class),
                mock(SandboxSpecFactory.class),
                mock(UserSandboxLock.class),
                mock(TaskAgentToolFactory.class),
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
