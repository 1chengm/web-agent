package com.mcc.webagent.agent.builder;

import com.mcc.webagent.agent.sandbox.StdinDockerSandbox;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.filesystem.model.EditResult;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.model.FileData;
import io.agentscope.harness.agent.filesystem.model.FileInfo;
import io.agentscope.harness.agent.filesystem.model.FileUploadResponse;
import io.agentscope.harness.agent.filesystem.model.GrepMatch;
import io.agentscope.harness.agent.filesystem.model.GrepResult;
import io.agentscope.harness.agent.filesystem.model.LsResult;
import io.agentscope.harness.agent.filesystem.model.ReadResult;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import io.agentscope.harness.agent.filesystem.sandbox.PinnedSandboxFilesystem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link BuilderFilesystemTools} 单元测试：验证覆写单文件、批量写多文件、
 * 固定骨架基线硬保护、路径防穿越以及 edit/read/list/grep 委托逻辑。
 *
 * @author web-agent
 * @since 2026-11-25
 */
class BuilderFilesystemToolsTest {

    private AbstractSandboxFilesystem fs;
    private Toolkit toolkit;

    @BeforeEach
    void setUp() {
        fs = mock(AbstractSandboxFilesystem.class);
        toolkit = BuilderFilesystemTools.createToolkit(fs);
    }

    @Test
    void registersAllExpectedBuilderTools() {
        assertThat(toolkit.getToolNames()).containsExactlyInAnyOrder(
                BuilderFilesystemTools.TOOL_WRITE_FILE,
                BuilderFilesystemTools.TOOL_WRITE_FILES,
                BuilderFilesystemTools.TOOL_EDIT_FILE,
                BuilderFilesystemTools.TOOL_READ_FILE,
                BuilderFilesystemTools.TOOL_LIST_FILES,
                BuilderFilesystemTools.TOOL_GREP_FILES);
    }

    @Test
    @SuppressWarnings("unchecked")
    void writeFileOverwritesDirectlyViaUploadFiles() {
        when(fs.uploadFiles(any(), anyList()))
                .thenReturn(List.of(FileUploadResponse.success("src/views/HomeView.vue")));

        ToolResultBlock result = invoke(BuilderFilesystemTools.TOOL_WRITE_FILE, Map.of(
                "path", "/workspace/src/views/HomeView.vue",
                "content", "<template><div>中文主页</div></template>"));

        assertThat(extractText(result)).contains("已写入 src/views/HomeView.vue");

        ArgumentCaptor<List<Map.Entry<String, byte[]>>> captor = ArgumentCaptor.forClass(List.class);
        verify(fs).uploadFiles(any(), captor.capture());
        assertThat(captor.getValue()).hasSize(1);
        assertThat(captor.getValue().get(0).getKey()).isEqualTo("src/views/HomeView.vue");
        assertThat(new String(captor.getValue().get(0).getValue(), StandardCharsets.UTF_8))
                .contains("中文主页");
    }

    @Test
    @SuppressWarnings("unchecked")
    void writeFilesUploadsBatchAtomically() {
        when(fs.uploadFiles(any(), anyList())).thenReturn(List.of(
                FileUploadResponse.success("src/data/site.ts"),
                FileUploadResponse.success("src/views/HomeView.vue")));

        ToolResultBlock result = invoke(BuilderFilesystemTools.TOOL_WRITE_FILES, Map.of(
                "files", List.of(
                        Map.of("path", "src/data/site.ts", "content", "export const name = 'demo';"),
                        Map.of("path", "src/views/HomeView.vue", "content", "<template><main /></template>"))));

        assertThat(extractText(result)).contains("批量写入成功（共 2 个文件）")
                .contains("src/data/site.ts")
                .contains("src/views/HomeView.vue");

        ArgumentCaptor<List<Map.Entry<String, byte[]>>> captor = ArgumentCaptor.forClass(List.class);
        verify(fs).uploadFiles(any(), captor.capture());
        assertThat(captor.getValue()).hasSize(2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void writeFilesUsesSingleTarBatchWhenBackedByStdinDockerSandbox() throws Exception {
        StdinDockerSandbox stdinSandbox = mock(StdinDockerSandbox.class);
        when(stdinSandbox.isRunning()).thenReturn(true);
        PinnedSandboxFilesystem.markSandboxAcquired(stdinSandbox);
        PinnedSandboxFilesystem pinnedFs = new PinnedSandboxFilesystem(stdinSandbox);
        Toolkit batchToolkit = BuilderFilesystemTools.createToolkit(pinnedFs);

        AgentTool tool = batchToolkit.getTool(BuilderFilesystemTools.TOOL_WRITE_FILES);
        ToolCallParam param = ToolCallParam.builder()
                .toolUseBlock(ToolUseBlock.builder().id("call-batch").name(BuilderFilesystemTools.TOOL_WRITE_FILES).input(Map.of()).build())
                .input(Map.of("files", List.of(
                        Map.of("path", "src/a.ts", "content", "export const a = 1;"),
                        Map.of("path", "src/b.ts", "content", "export const b = 2;"),
                        Map.of("path", "src/c.vue", "content", "<template><div /></template>"))))
                .runtimeContext(RuntimeContext.builder().userId("1").sessionId("s-1").build())
                .build();

        ToolResultBlock result = tool.callAsync(param).block();
        assertThat(extractText(result)).contains("批量写入成功（共 3 个文件）");

        ArgumentCaptor<List<Map.Entry<String, byte[]>>> captor = ArgumentCaptor.forClass(List.class);
        verify(stdinSandbox).uploadFilesBatch(captor.capture());
        verify(stdinSandbox, never()).uploadFile(anyString(), any());
        assertThat(captor.getValue()).hasSize(3);
    }

    @Test
    void writeFilesRunsInlineBuildWhenRequested() {
        when(fs.uploadFiles(any(), anyList()))
                .thenReturn(List.of(FileUploadResponse.success("src/views/HomeView.vue")));
        when(fs.execute(any(), anyString(), anyInt()))
                .thenReturn(new ExecuteResponse("built in 1.2s", 0, false));

        ToolResultBlock result = invoke(BuilderFilesystemTools.TOOL_WRITE_FILES, Map.of(
                "files", List.of(Map.of("path", "src/views/HomeView.vue", "content", "<template><h1 /></template>")),
                "run_build", true));

        assertThat(extractText(result))
                .contains("批量写入成功（共 1 个文件）")
                .contains("[pnpm run build 成功 (exit=0)")
                .contains("built in 1.2s");
        verify(fs).execute(any(), eq("cd /workspace && pnpm run build && test -f /workspace/dist/index.html"), eq(120));
    }

    @Test
    void blocksWritingLockedScaffoldFilesAndUnsafePaths() {
        assertThat(extractText(invoke(BuilderFilesystemTools.TOOL_WRITE_FILE, Map.of(
                "path", "vite.config.ts", "content", "bad"))))
                .contains("禁止修改固定骨架基线文件");

        assertThat(extractText(invoke(BuilderFilesystemTools.TOOL_WRITE_FILE, Map.of(
                "path", "src/main.ts", "content", "bad"))))
                .contains("禁止修改固定骨架基线文件");

        assertThat(extractText(invoke(BuilderFilesystemTools.TOOL_WRITE_FILE, Map.of(
                "path", ".env.local", "content", "KEY=1"))))
                .contains("禁止创建或修改环境变量文件");

        assertThat(extractText(invoke(BuilderFilesystemTools.TOOL_WRITE_FILE, Map.of(
                "path", "../outside.txt", "content", "bad"))))
                .contains("禁止路径穿越");

        assertThat(extractText(invoke(BuilderFilesystemTools.TOOL_WRITE_FILE, Map.of(
                "path", "/etc/passwd", "content", "bad"))))
                .contains("禁止访问 /workspace 以外的绝对路径");

        verify(fs, never()).uploadFiles(any(), anyList());
    }

    @Test
    void editFileDelegatesToFilesystemAndProtectsScaffold() {
        when(fs.edit(any(), eq("index.html"), eq("Web App"), eq("作品集"), eq(false)))
                .thenReturn(EditResult.ok("index.html", 1));

        ToolResultBlock ok = invoke(BuilderFilesystemTools.TOOL_EDIT_FILE, Map.of(
                "path", "index.html",
                "old_string", "Web App",
                "new_string", "作品集"));
        assertThat(extractText(ok)).contains("已更新 index.html（替换 1 处）");

        ToolResultBlock blocked = invoke(BuilderFilesystemTools.TOOL_EDIT_FILE, Map.of(
                "path", "tsconfig.json",
                "old_string", "true",
                "new_string", "false"));
        assertThat(extractText(blocked)).contains("禁止修改固定骨架基线文件");
        verify(fs, never()).edit(any(), eq("tsconfig.json"), anyString(), anyString(), anyBoolean());
    }

    @Test
    void readListAndGrepDelegateProperly() {
        when(fs.read(any(), eq("index.html"), anyInt(), anyInt()))
                .thenReturn(ReadResult.success(FileData.create("<title>App</title>")));
        when(fs.ls(any(), eq(".")))
                .thenReturn(LsResult.success(List.of(
                        FileInfo.ofDir("src", "2026-11-25"),
                        FileInfo.ofFile("index.html", 200, "2026-11-25"))));
        when(fs.grep(any(), eq("HomeView"), eq("src"), eq("*.ts")))
                .thenReturn(GrepResult.success(List.of(new GrepMatch("src/router/index.ts", 2, "import HomeView"))));

        assertThat(extractText(invoke(BuilderFilesystemTools.TOOL_READ_FILE, Map.of("path", "index.html"))))
                .contains("<title>App</title>");
        assertThat(extractText(invoke(BuilderFilesystemTools.TOOL_LIST_FILES, Map.of())))
                .contains("[DIR]  src").contains("[FILE] index.html");
        assertThat(extractText(invoke(BuilderFilesystemTools.TOOL_GREP_FILES,
                Map.of("pattern", "HomeView", "glob", "*.ts"))))
                .contains("src/router/index.ts:2: import HomeView");
    }

    @Test
    void concurrentEditsOnSameFileExecuteSeriallyWithoutLostUpdate() throws Exception {
        java.util.concurrent.atomic.AtomicInteger inFlight = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicInteger maxConcurrent = new java.util.concurrent.atomic.AtomicInteger(0);
        when(fs.edit(any(), eq("src/views/HomeView.vue"), anyString(), anyString(), anyBoolean()))
                .thenAnswer(inv -> {
                    int now = inFlight.incrementAndGet();
                    maxConcurrent.accumulateAndGet(now, Math::max);
                    Thread.sleep(60);
                    inFlight.decrementAndGet();
                    return EditResult.ok("src/views/HomeView.vue", 1);
                });

        AgentTool editTool = toolkit.getTool(BuilderFilesystemTools.TOOL_EDIT_FILE);
        RuntimeContext ctx = RuntimeContext.builder().userId("1").sessionId("s-1").build();
        var m1 = editTool.callAsync(ToolCallParam.builder()
                .toolUseBlock(ToolUseBlock.builder().id("c1").name("edit_file").input(Map.of()).build())
                .input(Map.of("path", "src/views/HomeView.vue", "old_string", "A", "new_string", "A2"))
                .runtimeContext(ctx).build());
        var m2 = editTool.callAsync(ToolCallParam.builder()
                .toolUseBlock(ToolUseBlock.builder().id("c2").name("edit_file").input(Map.of()).build())
                .input(Map.of("path", "src/views/HomeView.vue", "old_string", "B", "new_string", "B2"))
                .runtimeContext(ctx).build());
        var m3 = editTool.callAsync(ToolCallParam.builder()
                .toolUseBlock(ToolUseBlock.builder().id("c3").name("edit_file").input(Map.of()).build())
                .input(Map.of("path", "src/views/HomeView.vue", "old_string", "C", "new_string", "C2"))
                .runtimeContext(ctx).build());

        reactor.core.publisher.Mono.zip(m1, m2, m3).block();
        assertThat(maxConcurrent.get()).isEqualTo(1);
    }

    private ToolResultBlock invoke(String toolName, Map<String, Object> args) {
        AgentTool tool = toolkit.getTool(toolName);
        assertThat(tool).as("tool %s should be registered", toolName).isNotNull();
        ToolCallParam param = ToolCallParam.builder()
                .toolUseBlock(ToolUseBlock.builder().id("call-1").name(toolName).input(args).build())
                .input(args)
                .runtimeContext(RuntimeContext.builder().userId("1").sessionId("s-1").build())
                .build();
        return tool.callAsync(param).block();
    }

    private static String extractText(ToolResultBlock block) {
        if (block == null || block.getOutput() == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        block.getOutput().forEach(b -> {
            if (b instanceof TextBlock tb && tb.getText() != null) {
                sb.append(tb.getText());
            }
        });
        return sb.toString();
    }
}
