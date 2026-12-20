package com.mcc.webagent.agent.task;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.mode.TaskModeHandler;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.agent.sandbox.LazySandboxFilesystem;
import com.mcc.webagent.agent.sandbox.LazyTaskSandboxSession;
import com.mcc.webagent.agent.sandbox.SandboxSpecFactory;
import com.mcc.webagent.agent.sandbox.UserSandboxLock;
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
import io.agentscope.harness.agent.DistributedStore;
import io.agentscope.harness.agent.filesystem.RoutedSandboxFilesystem;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.model.FileDownloadResponse;
import io.agentscope.harness.agent.filesystem.sandbox.SandboxBackedFilesystem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Task 模式沙箱与工具核心单元测试：
 * 覆盖 {@link TaskFilesystemTools} 路径与动态 Vue 锁防护、{@link PublishWorkspaceFilesTool} 安全提取与事件推送、
 * {@link LazyTaskSandboxSession} 零容器懒启动、{@link TaskModeHandler} 模型槽位回退链及 {@link RoutedSandboxFilesystem} 路由契约。
 *
 * @author web-agent
 * @since 2026-12-19
 */
class TaskSandboxAndToolsTest {

    @Test
    void taskFilesystemPathValidationShouldProtectSkillsCacheTraversalAndDynamicVueLock() {
        // 1. 合法路径标准化
        assertEquals("output/chart.png", TaskFilesystemTools.normalizeAndValidatePath("/workspace/output/chart.png", true, false));
        assertEquals("src/App.vue", TaskFilesystemTools.normalizeAndValidatePath("./src/App.vue", true, true));

        // 2. 路径穿越与越界绝对路径永远拦截
        assertThrows(IllegalArgumentException.class,
                () -> TaskFilesystemTools.normalizeAndValidatePath("../etc/passwd", false, false));
        assertThrows(IllegalArgumentException.class,
                () -> TaskFilesystemTools.normalizeAndValidatePath("/etc/hosts", false, false));

        // 3. .skills-cache/ 与 uploads/ 永远禁止写入（允许读取），node_modules/ / dist/ / .git/ 禁止写入
        assertEquals(".skills-cache/global/pg/demo/SKILL.md",
                TaskFilesystemTools.normalizeAndValidatePath(".skills-cache/global/pg/demo/SKILL.md", false, false));
        assertEquals("uploads/sales.csv",
                TaskFilesystemTools.normalizeAndValidatePath("uploads/sales.csv", false, false));
        assertThrows(IllegalArgumentException.class,
                () -> TaskFilesystemTools.normalizeAndValidatePath(".skills-cache/global/pg/demo/scripts/run.py", true, false));
        assertThrows(IllegalArgumentException.class,
                () -> TaskFilesystemTools.normalizeAndValidatePath("uploads/sales.csv", true, false));
        assertThrows(IllegalArgumentException.class,
                () -> TaskFilesystemTools.normalizeAndValidatePath("node_modules/vue/index.js", true, false));

        // 4. 动态 Vue 骨架锁：未初始化 Vue 项目时允许写普通文件；初始化后锁定 vite.config.ts / src/main.ts
        assertEquals("vite.config.ts", TaskFilesystemTools.normalizeAndValidatePath("vite.config.ts", true, false));
        assertThrows(IllegalArgumentException.class,
                () -> TaskFilesystemTools.normalizeAndValidatePath("vite.config.ts", true, true));
        assertThrows(IllegalArgumentException.class,
                () -> TaskFilesystemTools.normalizeAndValidatePath("src/main.ts", true, true));
    }

    @Test
    void lazyTaskSandboxSessionShouldNeverAcquireLockOrStartWhenUntouched(@TempDir Path tempDir) {
        SandboxSpecFactory specFactory = mock(SandboxSpecFactory.class);
        UserSandboxLock userSandboxLock = mock(UserSandboxLock.class);
        DistributedStore store = mock(DistributedStore.class);
        ArtifactManager artifactManager = mock(ArtifactManager.class);
        AgentEventMapper mapper = mock(AgentEventMapper.class);

        TurnExecutionContext ctx = TurnExecutionContext.builder()
                .userId(10L).conversationId(20L).turnId(30L).sessionId("task-20")
                .mode(AgentModeEnum.TASK).userContent("我们讨论一下需求方案").eventMapper(mapper).build();

        WebAgentProperties props = new WebAgentProperties();
        props.getSkill().setCacheRootDir(tempDir.toString());
        try (LazyTaskSandboxSession session = new LazyTaskSandboxSession(
                ctx, props, specFactory, userSandboxLock, store, artifactManager)) {
            LazySandboxFilesystem lazyFs = session.filesystem();

            // 验证继承自 SandboxBackedFilesystem 且可安全包装为 RoutedSandboxFilesystem（避免降级 CompositeFilesystem）
            assertInstanceOf(SandboxBackedFilesystem.class, lazyFs);
            RoutedSandboxFilesystem routed = new RoutedSandboxFilesystem(lazyFs, Map.of());
            assertInstanceOf(RoutedSandboxFilesystem.class, routed);
            assertFalse(session.isStarted());
        }

        verifyNoInteractions(userSandboxLock, specFactory, store);
    }

    @Test
    void publishWorkspaceFilesToolShouldValidateArchiveAndEmitReadyArtifactEvent() {
        LazyTaskSandboxSession session = mock(LazyTaskSandboxSession.class);
        ArtifactManager artifactManager = mock(ArtifactManager.class);
        AgentEventMapper eventMapper = mock(AgentEventMapper.class);

        TurnExecutionContext ctx = TurnExecutionContext.builder()
                .userId(10L).conversationId(20L).turnId(30L).sessionId("task-20")
                .mode(AgentModeEnum.TASK).userContent("画图").eventMapper(eventMapper).build();

        when(session.turnContext()).thenReturn(ctx);

        byte[] pngBytes = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A};
        when(session.execute(contains("os.path.realpath"), anyInt()))
                .thenReturn(new ExecuteResponse("", 0, false));
        when(session.downloadFiles(eq(List.of("/workspace/output/chart.png"))))
                .thenReturn(List.of(FileDownloadResponse.success("/workspace/output/chart.png", pngBytes)));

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

        PublishWorkspaceFilesTool tool = new PublishWorkspaceFilesTool(session, artifactManager, new WebAgentProperties());

        // 1. 合法文件发布成功
        ToolCallParam okParam = ToolCallParam.builder()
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

        // 2. 禁止发布 .skills-cache/ 或路径穿越文件
        ToolCallParam badParam = ToolCallParam.builder()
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
    }

    @Test
    void taskModeHandlerBuildEffectiveUserPromptShouldInjectVueRulesOnlyWhenSiteOrSelectionPresent() {
        TaskModeHandler handler = new TaskModeHandler(
                new WebAgentProperties(), null, null, null, null, null, null, null);

        // 1. 纯脚本/数据分析任务（无 siteId、无选区）→ 不注入 Vue 网页规则，保持提示词清爽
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

        // 2. 已绑定站点或存在选区时 → 按需注入 <web_app_edit_rules> 与 <selected_elements>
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
