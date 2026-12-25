package com.mcc.webagent.agent.tool;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link RunCodeTool} 单元测试：验证参数校验、超时夹逼、首轮懒注入与次轮去冗余载荷、非 0 退出码错误映射。
 *
 * @author web-agent
 * @since 2026-12-26
 */
class RunCodeToolTest {

    @Test
    void validatesRequiredCodeAndClampsTimeoutSeconds() {
        RunCodeTool tool = new RunCodeTool();

        assertThat(RunCodeTool.parseTimeoutSeconds(null)).isEqualTo(RunCodeTool.DEFAULT_TIMEOUT_SECONDS);
        assertThat(RunCodeTool.parseTimeoutSeconds(3)).isEqualTo(RunCodeTool.MIN_TIMEOUT_SECONDS);
        assertThat(RunCodeTool.parseTimeoutSeconds(9999)).isEqualTo(RunCodeTool.MAX_TIMEOUT_SECONDS);
        assertThat(RunCodeTool.parseTimeoutSeconds("240")).isEqualTo(240);

        ToolCallParam emptyParam = mock(ToolCallParam.class);
        when(emptyParam.getInput()).thenReturn(Map.of("code", "   "));
        ToolResultBlock emptyRes = tool.executeCode(emptyParam);
        assertThat(emptyRes.getState()).isEqualTo(ToolResultState.ERROR);

        ToolCallParam hugeParam = mock(ToolCallParam.class);
        when(hugeParam.getInput()).thenReturn(Map.of("code", "a".repeat(RunCodeTool.MAX_CODE_CHARS + 1)));
        ToolResultBlock hugeRes = tool.executeCode(hugeParam);
        assertThat(hugeRes.getState()).isEqualTo(ToolResultState.ERROR);
    }

    @Test
    void bootstrapsFallbackRuntimeOnceAndSkipsBase64OnSubsequentCalls() {
        RunCodeTool tool = new RunCodeTool();
        AbstractSandboxFilesystem fs = mock(AbstractSandboxFilesystem.class);
        when(fs.execute(any(), anyString(), anyInt()))
                .thenReturn(new ExecuteResponse("{\"ok\":true}", 0, false));

        RuntimeContext rc = RuntimeContext.builder().userId("1").sessionId("task-ptc").build();
        rc.put(AbstractFilesystem.class, fs);

        ToolCallParam param1 = mock(ToolCallParam.class);
        when(param1.getRuntimeContext()).thenReturn(rc);
        when(param1.getInput()).thenReturn(Map.of("code", "return { ok: true };", "timeoutSeconds", 90));

        ToolResultBlock res1 = tool.executeCode(param1);
        assertThat(res1.getState()).isNotEqualTo(ToolResultState.ERROR);
        assertThat(((TextBlock) res1.getOutput().get(0)).getText()).isEqualTo("{\"ok\":true}");

        ToolCallParam param2 = mock(ToolCallParam.class);
        when(param2.getRuntimeContext()).thenReturn(rc);
        when(param2.getInput()).thenReturn(Map.of("code", "return 42;"));

        ToolResultBlock res2 = tool.executeCode(param2);
        assertThat(res2.getState()).isNotEqualTo(ToolResultState.ERROR);

        ArgumentCaptor<String> cmdCaptor = ArgumentCaptor.forClass(String.class);
        verify(fs, times(2)).execute(eq(rc), cmdCaptor.capture(), anyInt());
        List<String> commands = cmdCaptor.getAllValues();

        assertThat(commands.get(0))
                .contains(RunCodeTool.PREINSTALLED_RUNNER_PATH)
                .contains("base64 -d")
                .contains("return { ok: true };");
        assertThat(commands.get(1))
                .contains(RunCodeTool.PREINSTALLED_RUNNER_PATH)
                .doesNotContain("base64 -d")
                .contains("return 42;");
    }

    @Test
    void returnsErrorToolResultWhenScriptExitsNonZero() {
        RunCodeTool tool = new RunCodeTool();
        AbstractSandboxFilesystem fs = mock(AbstractSandboxFilesystem.class);
        when(fs.execute(any(), anyString(), anyInt()))
                .thenReturn(new ExecuteResponse("SyntaxError: Unexpected token", 1, false));

        RuntimeContext rc = RuntimeContext.builder().userId("1").sessionId("task-ptc-err").build();
        rc.put(AbstractFilesystem.class, fs);

        ToolCallParam param = mock(ToolCallParam.class);
        when(param.getRuntimeContext()).thenReturn(rc);
        when(param.getInput()).thenReturn(Map.of("code", "const x: = 1;"));

        ToolResultBlock res = tool.executeCode(param);
        assertThat(res.getState()).isEqualTo(ToolResultState.ERROR);
        assertThat(((TextBlock) res.getOutput().get(0)).getText())
                .contains("Exit code: 1")
                .contains("SyntaxError");
    }
}
