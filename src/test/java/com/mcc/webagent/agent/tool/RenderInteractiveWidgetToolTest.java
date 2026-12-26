package com.mcc.webagent.agent.tool;

import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.ToolCallParam;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link RenderInteractiveWidgetTool} 单元测试。
 *
 * @author web-agent
 * @since 2026-12-26
 */
class RenderInteractiveWidgetToolTest {

    private final RenderInteractiveWidgetTool tool = new RenderInteractiveWidgetTool();

    @Test
    void emitsInlineWidgetArtifactAndPersistsInMessageBlocks() {
        List<SseEventTypeEnum> events = new ArrayList<>();
        AgentEventMapper mapper = new AgentEventMapper(
                99L, (turnId, type, payload) -> {
                    events.add(type);
                    return events.size();
                }, null);
        RuntimeContext rc = RuntimeContext.builder().userId("1").sessionId("chat-1").build();
        rc.put(AgentEventMapper.class, mapper);

        ToolCallParam param = ToolCallParam.builder()
                .input(Map.of(
                        "title", "房贷对比计算器",
                        "widgetType", "html",
                        "heightHint", 420,
                        "code", "<div><input type='range'/><button onclick=\"window.waBridge.sendPrompt('深入分析')\">分析</button></div>"))
                .runtimeContext(rc)
                .build();

        ToolResultBlock result = tool.execute(param);
        assertThat(result.getOutput().toString()).contains("\"success\":true");
        assertThat(events).containsExactly(SseEventTypeEnum.ARTIFACT_UPDATE);

        List<Map<String, Object>> blocks = mapper.snapshotBlocks();
        assertThat(blocks).hasSize(1);
        Map<String, Object> block = blocks.get(0);
        assertThat(block.get("kind")).isEqualTo(ArtifactKindEnum.INLINE_WIDGET.getCode());
        assertThat(block.get("status")).isEqualTo(ArtifactStatusEnum.READY.getStreamCode());
        assertThat(block.get("title")).isEqualTo("房贷对比计算器");
        @SuppressWarnings("unchecked")
        Map<String, Object> meta = (Map<String, Object>) block.get("meta");
        assertThat(meta.get("widgetType")).isEqualTo("html");
        assertThat(meta.get("heightHint")).isEqualTo(420);
        assertThat(String.valueOf(meta.get("code"))).contains("window.waBridge.sendPrompt");
    }

    @Test
    void rejectsBlankInputsAndOversizedCode() {
        RuntimeContext rc = RuntimeContext.builder().userId("1").sessionId("chat-1").build();
        rc.put(AgentEventMapper.class, new AgentEventMapper(1L, (t, e, p) -> 1, null));

        ToolResultBlock blankCode = tool.execute(ToolCallParam.builder()
                .input(Map.of("title", "测试", "code", "   "))
                .runtimeContext(rc)
                .build());
        assertThat(blankCode.getOutput().toString()).contains("code");

        String huge = "a".repeat(RenderInteractiveWidgetTool.MAX_CODE_CHARS + 1);
        ToolResultBlock oversized = tool.execute(ToolCallParam.builder()
                .input(Map.of("title", "超大组件", "code", huge))
                .runtimeContext(rc)
                .build());
        assertThat(oversized.getOutput().toString()).contains("64KB");
    }
}
