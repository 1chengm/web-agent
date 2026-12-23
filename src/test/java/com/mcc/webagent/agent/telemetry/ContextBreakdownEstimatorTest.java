package com.mcc.webagent.agent.telemetry;

import io.agentscope.core.message.Base64Source;
import io.agentscope.core.message.ImageBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ThinkingBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ContextBreakdownEstimator} 全 5 类 {@code ContentBlock} 与 {@code ToolSchema} 估算单元测试。
 *
 * @author web-agent
 * @since 2026-12-23
 */
class ContextBreakdownEstimatorTest {

    @Test
    void estimatesSystemToolsAndAllFiveMessageContentBlockTypes() {
        Msg sys = Msg.builder()
                .role(MsgRole.SYSTEM)
                .content(TextBlock.builder().text("你是一个代码助手，遵循严格的工程规范。").build())
                .build();

        Msg userWithImage = Msg.builder()
                .role(MsgRole.USER)
                .content(List.of(
                        TextBlock.builder().text("请分析这张架构图并生成代码").build(),
                        ImageBlock.builder().source(Base64Source.builder().mediaType("image/png").data("AAAA").build()).build()))
                .build();

        Msg assistantWithThinkingAndToolUse = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .content(List.of(
                        ThinkingBlock.builder().thinking("先读取项目结构再批量写入文件").build(),
                        ToolUseBlock.builder()
                                .id("call-1")
                                .name("write_files")
                                .input(Map.of("files", List.of(Map.of("path", "src/App.vue", "content", "console.log('hello');".repeat(50)))))
                                .build()))
                .build();

        Msg toolResult = Msg.builder()
                .role(MsgRole.TOOL)
                .content(List.of(
                        ToolResultBlock.builder()
                                .id("call-1")
                                .name("write_files")
                                .output(List.of(TextBlock.builder().text("Wrote src/App.vue (1050 bytes)\n".repeat(20)).build()))
                                .build()))
                .build();

        ToolSchema executeTool = ToolSchema.builder()
                .name("execute")
                .description("Execute shell commands inside the isolated container sandbox")
                .parameters(Map.of("type", "object", "properties", Map.of("command", Map.of("type", "string"))))
                .build();

        ContextBreakdown breakdown = ContextBreakdownEstimator.estimate(
                List.of(sys, userWithImage, assistantWithThinkingAndToolUse, toolResult),
                List.of(executeTool));

        assertThat(breakdown.systemTokens()).isGreaterThan(10);
        assertThat(breakdown.toolsTokens()).isGreaterThan(20);
        // 包含 ImageBlock (+512) + ToolUseBlock 大段代码 + ToolResultBlock 大段输出 + ThinkingBlock
        assertThat(breakdown.messageTokens()).isGreaterThan(800);
        assertThat(breakdown.total())
                .isEqualTo(breakdown.systemTokens() + breakdown.toolsTokens() + breakdown.messageTokens());
    }

    @Test
    void handlesEmptyInputsGracefully() {
        assertThat(ContextBreakdownEstimator.estimate(null, null)).isEqualTo(ContextBreakdown.ZERO);
        assertThat(ContextBreakdownEstimator.estimate(List.of(), List.of())).isEqualTo(ContextBreakdown.ZERO);
    }
}
