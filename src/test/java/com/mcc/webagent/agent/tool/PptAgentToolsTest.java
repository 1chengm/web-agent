package com.mcc.webagent.agent.tool;

import com.mcc.webagent.agent.context.PptRunContext;
import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.context.TurnPptContext;
import com.mcc.webagent.agent.mode.HarnessAgentExecutor;
import com.mcc.webagent.agent.mode.PptModeHandler;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.model.param.PptOutlineGenerateParam;
import com.mcc.webagent.model.param.PptSlideRewriteParam;
import com.mcc.webagent.model.vo.PptDeckVO;
import com.mcc.webagent.service.PptWorkflowService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PptAgentToolsTest {

    private PptWorkflowService pptWorkflowService;
    private PptAgentToolFactory toolFactory;
    private PptModeHandler modeHandler;

    @BeforeEach
    void setUp() {
        pptWorkflowService = Mockito.mock(PptWorkflowService.class);
        toolFactory = new PptAgentToolFactory(pptWorkflowService);
        modeHandler = new PptModeHandler(
                Mockito.mock(HarnessAgentExecutor.class),
                toolFactory,
                pptWorkflowService,
                null);
    }

    @Test
    void handlerDeclaresPptModeAgentIdAndPptModelSlotAndInjectsLiveDeckSummary() {
        assertThat(modeHandler.mode()).isEqualTo(AgentModeEnum.PPT);
        assertThat(modeHandler.agentId()).isEqualTo("ppt-maker");
        assertThat(modeHandler.primaryModelSlot()).isEqualTo(ModelSlotEnum.PPT);

        when(pptWorkflowService.buildAgentDeckSummary(1L, 42L))
                .thenReturn("deckId=9, title=年度汇报, status=OUTLINE_DRAFT, stage=OUTLINE, themeId=dark, revision=2");

        TurnExecutionContext ctx = TurnExecutionContext.builder()
                .userId(1L).conversationId(42L).turnId(100L).sessionId("chat-42")
                .mode(AgentModeEnum.PPT).userContent("请帮我确认大纲并开始生成")
                .attachmentIds(List.of(7L)).build();

        String effectivePrompt = modeHandler.buildEffectiveUserPrompt(ctx);
        assertThat(effectivePrompt)
                .contains("<current_ppt_deck_state>")
                .contains("deckId=9")
                .contains("themeId=dark")
                .contains("<attached_documents>")
                .contains("请帮我确认大纲并开始生成");
    }

    @Test
    void toolFactoryProducesFourStandardAgentToolsWithoutInternalContextInSchemaAndDelegatesToPptWorkflowService() {
        List<AgentTool> tools = toolFactory.createTools();
        assertThat(tools).extracting(AgentTool::getName).containsExactly(
                "generate_ppt_outline",
                "generate_ppt_deck",
                "edit_ppt_slide",
                "switch_ppt_theme");

        for (AgentTool tool : tools) {
            Map<String, Object> schema = tool.getParameters();
            assertThat(schema).containsEntry("type", "object");
            assertThat(String.valueOf(schema)).doesNotContain("RuntimeContext");
            assertThat(String.valueOf(schema)).doesNotContain("TurnPptContext");
        }

        PptDeckVO sampleVo = new PptDeckVO();
        sampleVo.setId(55L);
        sampleVo.setArtifactId(88L);
        sampleVo.setTitle("AI 时代架构");
        sampleVo.setStatus("OUTLINE_DRAFT");
        sampleVo.setStage("OUTLINE");
        sampleVo.setRevision(1);
        PptOutlineGenerateParam expectedOutlineParam = PptOutlineGenerateParam.builder()
                .userId(1L)
                .conversationId(42L)
                .turnId(100L)
                .topic("AI 时代架构")
                .slideCount(8)
                .themeId("dark")
                .attachmentIds(List.of(7L))
                .build();
        when(pptWorkflowService.generateOutline(eq(expectedOutlineParam), any(PptRunContext.class)))
                .thenReturn(sampleVo);

        RuntimeContext rc = RuntimeContext.builder().userId("1").sessionId("chat-42").build();
        rc.put(TurnPptContext.class, new TurnPptContext(1L, 42L, 100L, List.of(7L), null, new AtomicBoolean(false)));

        ToolCallParam callParam = ToolCallParam.builder()
                .input(Map.of("topic", "AI 时代架构", "slideCount", 8, "themeId", "dark"))
                .runtimeContext(rc)
                .build();

        ToolResultBlock result = tools.get(0).callAsync(callParam).block();
        assertThat(result).isNotNull();
        assertThat(result.getOutput().toString()).contains("55");
        verify(pptWorkflowService).generateOutline(eq(expectedOutlineParam), any(PptRunContext.class));

        PptSlideRewriteParam expectedRewriteParam = PptSlideRewriteParam.builder()
                .userId(1L)
                .conversationId(42L)
                .pageIndex(2)
                .instruction("精简要点")
                .build();
        when(pptWorkflowService.rewriteSlideByAgent(eq(expectedRewriteParam), any(PptRunContext.class)))
                .thenReturn(sampleVo);
        ToolCallParam editParam = ToolCallParam.builder()
                .input(Map.of("pageIndex", 2, "instruction", "精简要点"))
                .runtimeContext(rc)
                .build();
        ToolResultBlock editResult = tools.get(2).callAsync(editParam).block();
        assertThat(editResult).isNotNull();
        verify(pptWorkflowService).rewriteSlideByAgent(eq(expectedRewriteParam), any(PptRunContext.class));
    }
}
