package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.sandbox.LazyTaskSandboxSession;
import com.mcc.webagent.agent.sandbox.SandboxSpecFactory;
import com.mcc.webagent.agent.sandbox.UserSandboxLock;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ArtifactManager;
import io.agentscope.harness.agent.DistributedStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class TaskModeHandlerScratchTest {

    @Test
    void lazySandboxSessionShouldIsolatePerTurnScratchDirAndAutoCleanOnClose(@TempDir Path tempDir) throws Exception {
        WebAgentProperties props = new WebAgentProperties();
        props.getSkill().setCacheRootDir(tempDir.toString());

        TurnExecutionContext ctx1 = new TurnExecutionContext(
                10L, 20L, 101L, "task-20", AgentModeEnum.TASK, null, "hi", mock(AgentEventMapper.class), new AtomicBoolean(false));
        TurnExecutionContext ctx2 = new TurnExecutionContext(
                10L, 20L, 102L, "task-20", AgentModeEnum.TASK, null, "hi2", mock(AgentEventMapper.class), new AtomicBoolean(false));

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
}
