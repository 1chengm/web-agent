package com.mcc.webagent.common.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ToolOutputParser} {@code execute} 工具退出码提取单元测试。
 *
 * @author web-agent
 * @since 2026-12-23
 */
class ToolOutputParserTest {

    @Test
    void extractsExitCodeOnlyForExecuteTool() {
        assertThat(ToolOutputParser.extractExecuteExitCode("execute", "Exit code: 0\nOK")).isEqualTo(0);
        assertThat(ToolOutputParser.extractExecuteExitCode("execute", "  exit code: 127\ncommand not found")).isEqualTo(127);
        assertThat(ToolOutputParser.extractExecuteExitCode("EXECUTE", "Exit code: -1\nterminated")).isEqualTo(-1);

        // 非 execute 工具正文中出现类似文本绝不误提取
        assertThat(ToolOutputParser.extractExecuteExitCode("read_file", "Exit code: 1\nsome doc")).isNull();
        assertThat(ToolOutputParser.extractExecuteExitCode("web_fetch", "Exit code: 2")).isNull();
        assertThat(ToolOutputParser.extractExecuteExitCode(null, "Exit code: 0")).isNull();
        assertThat(ToolOutputParser.extractExecuteExitCode("execute", "stdout without exit header")).isNull();
    }
}
