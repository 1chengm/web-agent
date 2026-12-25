package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.memory.SharedUserMemoryStore;
import com.mcc.webagent.agent.middleware.SandboxUploadStagingMiddleware;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.agent.sandbox.SandboxSlotQuota;
import com.mcc.webagent.agent.tool.BatchWriteFilesTool;
import com.mcc.webagent.agent.tool.RunCodeTool;
import com.mcc.webagent.agent.tool.WebFetchAgentTool;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ArtifactManager;
import com.mcc.webagent.service.VisualSelectionService;
import com.mcc.webagent.strategy.sandbox.DockerSandboxStrategy;
import com.mcc.webagent.strategy.sandbox.SandboxProviderExecutor;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.model.Model;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.harness.agent.DistributedStore;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.remote.store.BaseStore;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TaskModeHandlerScratchTest {

    @Test
    void taskModeHandlerShouldInjectImOutputRulesOnlyForImChannels() {
        TaskModeHandler handler = new TaskModeHandler(
                new WebAgentProperties(),
                mock(HarnessAgentExecutor.class),
                mock(AgentSkillRepository.class),
                mock(SandboxProviderExecutor.class),
                mock(SandboxSlotQuota.class),
                mock(SandboxUploadStagingMiddleware.class),
                mock(VisualSelectionService.class),
                mock(ArtifactManager.class),
                null, null, null, null, null, null);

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

    @Test
    void buildsTaskAgentsViaUnifiedExecutorDenyingWriteFileAndIsolatingGroupMemory() {
        WebAgentProperties props = new WebAgentProperties();
        ModelFactory modelFactory = mock(ModelFactory.class);
        Model model = mock(Model.class);
        when(modelFactory.resolve(any()))
                .thenReturn(new ModelFactory.ResolvedModel(ModelSlotEnum.TASK, "task", "qwen4-max", model));

        DistributedStore distributedStore = mock(DistributedStore.class);
        BaseStore baseStore = mock(BaseStore.class);
        when(distributedStore.agentStateStore()).thenReturn(mock(AgentStateStore.class));
        when(distributedStore.baseStore()).thenReturn(baseStore);

        WebFetchAgentTool webFetchTool = new WebFetchAgentTool();
        HarnessAgentExecutor executor = new HarnessAgentExecutor(
                props, modelFactory, distributedStore, new SharedUserMemoryStore(baseStore), null, webFetchTool);
        SandboxProviderExecutor sandboxExecutor = new SandboxProviderExecutor(
                props, null, List.of(new DockerSandboxStrategy(props)));

        TaskModeHandler handler = new TaskModeHandler(
                props,
                executor,
                mock(AgentSkillRepository.class),
                sandboxExecutor,
                mock(SandboxSlotQuota.class),
                new SandboxUploadStagingMiddleware(mock(ArtifactManager.class)),
                mock(VisualSelectionService.class),
                mock(ArtifactManager.class),
                new BatchWriteFilesTool(), null, null, null, webFetchTool, new RunCodeTool());

        HarnessRunSpec dmSpec = handler.buildRunSpec(false, "hello");
        HarnessRunSpec groupSpec = handler.buildRunSpec(true, "hello");

        assertThat(TaskModeHandler.EVICTION_MAX_RESULT_CHARS).isEqualTo(50_000);
        assertThat(TaskModeHandler.EVICTION_PREVIEW_CHARS).isEqualTo(8_000);
        assertThat(dmSpec.systemPrompt())
                .contains("load_skill_through_path")
                .contains("write_files")
                .contains("run_code")
                .contains("declare const tools")
                .contains("tools.html2pdf")
                .contains("scratch/")
                .contains("output/")
                .contains("Promise.all")
                .contains("1 轮综合修正")
                .contains("<sandbox_environment>")
                .doesNotContain("load_skill ");

        try (HarnessAgent dmAgent = executor.buildAgent(dmSpec);
             HarnessAgent groupAgent = executor.buildAgent(groupSpec)) {
            assertThat(dmAgent.getWorkspaceManager().getFilesystem()).isInstanceOf(AbstractSandboxFilesystem.class);
            assertThat(groupAgent.getWorkspaceManager().getFilesystem()).isInstanceOf(AbstractSandboxFilesystem.class);

            Set<String> dmTools = dmAgent.getDelegate().getToolkit().getToolNames();
            Set<String> groupTools = groupAgent.getDelegate().getToolkit().getToolNames();

            assertThat(dmTools).doesNotContain("write_file");
            assertThat(dmTools).contains("write_files", "web_fetch", "read_file", "edit_file", "list_files", "grep_files", "glob_files");
            assertThat(dmTools).anyMatch(name -> name.startsWith("memory_"));

            assertThat(groupTools).doesNotContain("write_file");
            assertThat(groupTools).contains("write_files", "web_fetch", "read_file", "edit_file");
            assertThat(groupTools).noneMatch(name -> name.startsWith("memory_"));
        }
    }

    @Test
    void uploadStagingMiddlewareUsesPresignedCurlWithoutReadingJvmBytesAndFallsBackDifferentially() {
        ArtifactManager artifactManager = mock(ArtifactManager.class);
        AbstractSandboxFilesystem fs = mock(AbstractSandboxFilesystem.class);
        RuntimeContext rc = RuntimeContext.builder().userId("1").sessionId("task-1").build();
        SandboxUploadStagingMiddleware middleware = new SandboxUploadStagingMiddleware(artifactManager);

        ArtifactManager.StagedUploadRef ossRef = new ArtifactManager.StagedUploadRef(
                1L, "sales.csv", "uploads/sales.csv", "epsilon-prod", "attachments/sales.csv",
                "https://epsilon-prod.oss-cn-hangzhou.aliyuncs.com/attachments/sales.csv?sig=ok");
        when(fs.execute(eq(rc), contains("curl -fsSL"), anyInt()))
                .thenReturn(new ExecuteResponse("", 0, false));

        middleware.stageUploadsIntoSandbox(fs, rc, List.of(ossRef));
        verify(fs).execute(eq(rc), contains("uploads/sales.csv"), anyInt());
        verify(artifactManager, never()).readObjectBytes(any(), any());
        verify(fs, never()).uploadFiles(any(), any());

        ArtifactManager.StagedUploadRef existingRef = new ArtifactManager.StagedUploadRef(
                2L, "old.csv", "uploads/old.csv", "web-agent", "attachments/old.csv", null);
        ArtifactManager.StagedUploadRef missingRef = new ArtifactManager.StagedUploadRef(
                3L, "new.csv", "uploads/new.csv", "web-agent", "attachments/new.csv", null);
        when(fs.execute(eq(rc), eq("ls -1 uploads 2>/dev/null || true"), anyInt()))
                .thenReturn(new ExecuteResponse("old.csv\n", 0, false));
        when(artifactManager.readObjectBytes("web-agent", "attachments/new.csv"))
                .thenReturn("a,b".getBytes(StandardCharsets.UTF_8));

        middleware.stageUploadsIntoSandbox(fs, rc, List.of(existingRef, missingRef));
        verify(artifactManager, never()).readObjectBytes("web-agent", "attachments/old.csv");
        verify(fs).uploadFiles(eq(rc), argThat(entries ->
                entries.size() == 1 && "uploads/new.csv".equals(entries.get(0).getKey())));
    }
}
