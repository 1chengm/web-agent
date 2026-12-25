package com.mcc.webagent.agent.task;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.mode.TaskModeHandler;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.agent.tool.BatchWriteFilesTool;
import com.mcc.webagent.agent.tool.PublishWorkspaceFilesTool;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ArtifactManager;
import com.mcc.webagent.model.param.SaveWorkspaceFileParam;
import com.mcc.webagent.model.vo.WorkspaceFileArtifactVO;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.model.FileDownloadResponse;
import io.agentscope.harness.agent.filesystem.model.FileUploadResponse;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task 模式工具核心单元测试：
 * 覆盖 {@link BatchWriteFilesTool} 路径防护与批量上传、{@link PublishWorkspaceFilesTool} 安全提取与事件推送、
 * {@link TaskModeHandler} 提示词装配及模型槽位回退链。
 *
 * @author web-agent
 * @since 2026-12-19
 */
class TaskSandboxAndToolsTest {

    @Test
    void batchWriteFilesToolShouldValidatePathsAndUploadInSingleBatch() {
        assertEquals("output/chart.png", BatchWriteFilesTool.normalizeWorkspacePath("output/chart.png", true));
        assertEquals("src/App.vue", BatchWriteFilesTool.normalizeWorkspacePath("./src/App.vue", true));
        assertEquals(".skills-cache/global/pg/demo/SKILL.md",
                BatchWriteFilesTool.normalizeWorkspacePath(".skills-cache/global/pg/demo/SKILL.md", false));
        assertEquals("uploads/sales.csv",
                BatchWriteFilesTool.normalizeWorkspacePath("uploads/sales.csv", false));

        assertThrows(IllegalArgumentException.class,
                () -> BatchWriteFilesTool.normalizeWorkspacePath("/workspace/output/chart.png", true));

        assertThrows(IllegalArgumentException.class,
                () -> BatchWriteFilesTool.normalizeWorkspacePath("../etc/passwd", false));
        assertThrows(IllegalArgumentException.class,
                () -> BatchWriteFilesTool.normalizeWorkspacePath("/etc/hosts", false));
        assertThrows(IllegalArgumentException.class,
                () -> BatchWriteFilesTool.normalizeWorkspacePath(".skills-cache/global/pg/demo/scripts/run.py", true));
        assertThrows(IllegalArgumentException.class,
                () -> BatchWriteFilesTool.normalizeWorkspacePath("uploads/sales.csv", true));
        assertThrows(IllegalArgumentException.class,
                () -> BatchWriteFilesTool.normalizeWorkspacePath("node_modules/vue/index.js", true));
        assertThrows(IllegalArgumentException.class,
                () -> BatchWriteFilesTool.normalizeWorkspacePath(".env.local", true));

        AbstractSandboxFilesystem fs = mock(AbstractSandboxFilesystem.class);
        when(fs.uploadFiles(any(), any())).thenReturn(List.of(
                FileUploadResponse.success("a.py"), FileUploadResponse.success("b.py")));
        RuntimeContext rc = RuntimeContext.builder().userId("10").sessionId("task-20").build();
        rc.put(AbstractFilesystem.class, fs);

        BatchWriteFilesTool tool = new BatchWriteFilesTool();
        ToolCallParam param = ToolCallParam.builder()
                .runtimeContext(rc)
                .input(Map.of("files", List.of(
                        Map.of("path", "a.py", "content", "print(1)"),
                        Map.of("path", "b.py", "content", "print(2)"))))
                .build();
        ToolResultBlock res = tool.callAsync(param).block();
        assertNotNull(res);
        assertTrue(res.getOutput().toString().contains("共 2 个文件"));
        verify(fs, times(1)).uploadFiles(eq(rc), argThat(list -> list.size() == 2));
    }

    @Test
    void publishWorkspaceFilesToolShouldValidateArchiveAndEmitReadyArtifactEvent() {
        AbstractSandboxFilesystem fs = mock(AbstractSandboxFilesystem.class);
        ArtifactManager artifactManager = mock(ArtifactManager.class);
        AgentEventMapper eventMapper = mock(AgentEventMapper.class);

        TurnExecutionContext ctx = TurnExecutionContext.builder()
                .userId(10L).conversationId(20L).turnId(30L).sessionId("task-20")
                .mode(AgentModeEnum.TASK).userContent("画图").eventMapper(eventMapper).build();

        RuntimeContext rc = RuntimeContext.builder().userId("10").sessionId("task-20").build();
        rc.put(TurnExecutionContext.class, ctx);
        rc.put(AbstractFilesystem.class, fs);

        byte[] pngBytes = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A};
        when(fs.execute(eq(rc), contains("os.path.realpath"), anyInt()))
                .thenReturn(new ExecuteResponse("", 0, false));
        when(fs.downloadFiles(eq(rc), eq(List.of("output/chart.png"))))
                .thenReturn(List.of(FileDownloadResponse.success("output/chart.png", pngBytes)));

        WorkspaceFileArtifactVO savedVo = WorkspaceFileArtifactVO.builder()
                .artifactId(501L)
                .title("销售趋势图")
                .filename("chart.png")
                .sourcePath("output/chart.png")
                .contentType("image/png")
                .sizeBytes((long) pngBytes.length)
                .extension("png")
                .previewMode("image")
                .description("2026 Q4 营收")
                .previewUrl("/api/artifacts/501/raw")
                .downloadUrl("/api/artifacts/501/download")
                .createdAt(OffsetDateTime.now())
                .build();
        when(artifactManager.insertWorkspaceFile(any())).thenReturn(savedVo);

        PublishWorkspaceFilesTool tool = new PublishWorkspaceFilesTool(artifactManager, new WebAgentProperties());

        ToolCallParam okParam = ToolCallParam.builder()
                .runtimeContext(rc)
                .input(Map.of("files", List.of(Map.of(
                        "path", "output/chart.png",
                        "title", "销售趋势图",
                        "description", "2026 Q4 营收"))))
                .build();
        ToolResultBlock okResult = tool.callAsync(okParam).block();
        assertNotNull(okResult);
        assertTrue(okResult.getOutput().toString().contains("501"));

        ArgumentCaptor<SaveWorkspaceFileParam> saveCaptor = ArgumentCaptor.forClass(SaveWorkspaceFileParam.class);
        verify(artifactManager).insertWorkspaceFile(saveCaptor.capture());
        assertEquals(10L, saveCaptor.getValue().getUserId());
        assertEquals(20L, saveCaptor.getValue().getConversationId());
        assertEquals("chart.png", saveCaptor.getValue().getFilename());
        assertEquals("output/chart.png", saveCaptor.getValue().getSourcePath());

        verify(eventMapper).emitArtifactUpdate(
                eq(501L),
                eq(ArtifactKindEnum.WORKSPACE_FILE),
                eq(ArtifactStatusEnum.READY),
                eq("销售趋势图"),
                isNull(),
                isNull(),
                eq("/api/artifacts/501/raw"),
                eq("/api/artifacts/501/download"),
                argThat((Map<String, Object> meta) ->
                        "chart.png".equals(meta.get("filename")) && "image/png".equals(meta.get("contentType"))));

        ToolCallParam badParam = ToolCallParam.builder()
                .runtimeContext(rc)
                .input(Map.of("files", List.of(Map.of("path", ".skills-cache/global/pg/a/SKILL.md"))))
                .build();
        ToolResultBlock badResult = tool.callAsync(badParam).block();
        assertNotNull(badResult);
        assertTrue(badResult.getOutput().toString().contains("禁止") || badResult.getOutput().toString().contains("失败"));
        verify(artifactManager, times(1)).insertWorkspaceFile(any());
    }

    @Test
    void modelFactoryShouldCentralizeModelSlotFallbackFromTaskToChat() {
        WebAgentProperties props = new WebAgentProperties();
        WebAgentProperties.ModelSlot chatSlot = new WebAgentProperties.ModelSlot();
        chatSlot.setProvider("openai");
        chatSlot.setModel("qwen4-max");
        chatSlot.setApiKey("sk-test");
        props.getModels().getSlots().put("chat", chatSlot);

        ModelFactory factoryWithoutTask = new ModelFactory(props, null);
        assertEquals(ModelSlotEnum.CHAT, factoryWithoutTask.resolve(ModelSlotEnum.TASK).getSlot());

        WebAgentProperties.ModelSlot taskSlot = new WebAgentProperties.ModelSlot();
        taskSlot.setProvider("openai");
        taskSlot.setModel("qwen4-task");
        taskSlot.setApiKey("sk-test-task");
        props.getModels().getSlots().put("task", taskSlot);

        ModelFactory factoryWithTask = new ModelFactory(props, null);
        assertEquals(ModelSlotEnum.TASK, factoryWithTask.resolve(ModelSlotEnum.TASK).getSlot());
        assertEquals("qwen4-task", factoryWithTask.resolve(ModelSlotEnum.TASK).getModelName());

        assertEquals(ModelSlotEnum.CHAT, factoryWithTask.resolveFirstAvailable("compact", "memory", "chat").orElseThrow().getSlot());

        WebAgentProperties.ModelSlot compactSlot = new WebAgentProperties.ModelSlot();
        compactSlot.setProvider("openai");
        compactSlot.setModel("qwen3.8-flash");
        compactSlot.setApiKey("sk-test-compact");
        props.getModels().getSlots().put("compact", compactSlot);

        ModelFactory factoryWithCompact = new ModelFactory(props, null);
        assertEquals(ModelSlotEnum.COMPACT, factoryWithCompact.resolveFirstAvailable("compact", "memory", "chat").orElseThrow().getSlot());
        assertEquals("qwen3.8-flash", factoryWithCompact.resolveFirstAvailable("compact", "memory", "chat").orElseThrow().getModelName());
    }

    @Test
    void taskModeHandlerBuildEffectiveUserPromptShouldInjectVueRulesOnlyWhenSiteOrSelectionPresent() {
        TaskModeHandler handler = new TaskModeHandler(
                new WebAgentProperties(), null, null, null, null, null, null, null,
                null, null, null, null, null, null);

        TurnExecutionContext scriptCtx = TurnExecutionContext.builder()
                .userId(10L).conversationId(20L).turnId(30L).sessionId("task-20")
                .mode(AgentModeEnum.TASK).userContent("帮我把图表画出来")
                .eventMapper(mock(AgentEventMapper.class)).build();
        String scriptPrompt = handler.buildEffectiveUserPrompt(
                scriptCtx, "", List.of("/workspace/uploads/sales.csv"));
        assertFalse(scriptPrompt.contains("<web_app_edit_rules>"));
        assertTrue(scriptPrompt.contains("<uploaded_files>"));
        assertTrue(scriptPrompt.contains("/workspace/uploads/sales.csv"));
        assertTrue(scriptPrompt.endsWith("帮我把图表画出来"));

        TurnExecutionContext siteCtx = TurnExecutionContext.builder()
                .userId(10L).conversationId(20L).turnId(31L).sessionId("task-20")
                .mode(AgentModeEnum.TASK).siteId(55L).userContent("修改按钮颜色")
                .eventMapper(mock(AgentEventMapper.class)).build();
        String sitePrompt = handler.buildEffectiveUserPrompt(
                siteCtx, "<selected_elements>HeroButton</selected_elements>", List.of());
        assertTrue(sitePrompt.contains("<web_app_edit_rules>"));
        assertTrue(sitePrompt.contains("<selected_elements>HeroButton</selected_elements>"));
        assertTrue(sitePrompt.endsWith("修改按钮颜色"));
    }
}
