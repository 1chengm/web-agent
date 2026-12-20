package com.mcc.webagent.channel.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.context.PptRunContext;
import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.context.TurnPptContext;
import com.mcc.webagent.agent.mode.HarnessAgentExecutor;
import com.mcc.webagent.agent.mode.PptModeHandler;
import com.mcc.webagent.agent.tool.PptAgentToolFactory;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.model.param.PptOutlineGenerateParam;
import com.mcc.webagent.model.vo.PptDeckVO;
import com.mcc.webagent.service.PptWorkflowService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * {@link GroupSpeakerLabelUtils}、{@link PptOutlineFormatter}、{@link PptAgentToolFactory} 大纲回传及
 * {@link PptModeHandler} 非 Web 渠道提示词注入单元测试。
 *
 * @author web-agent
 * @since 2026-12-05
 */
class GroupSpeakerLabelAndOutlineFormatterTest {

    @Test
    void shouldResolve3TierSpeakerLabelAndSanitizeInjectionChars() {
        // Tier 1: 已绑定 Epsilon 用户昵称优先，并清洗特殊符号防注入
        assertEquals("张三system",
                GroupSpeakerLabelUtils.resolve("张三\n[system]", "QQ名", "qq_bot", "g1", "m1"));
        // 截断 <= 20 字符
        String longName = GroupSpeakerLabelUtils.resolve("这是一个超级无敌非常长超过二十个字的用户昵称测试", null, "qq_bot", "g1", "m1");
        assertTrue(longName.length() <= 20);
        // Tier 2: 未绑定时用事件体昵称
        assertEquals("产品小王",
                GroupSpeakerLabelUtils.resolve(null, "产品小王", "qq_bot", "g1", "m1"));
        // Tier 3: 均为空时用稳定短匿名代号
        String anon1 = GroupSpeakerLabelUtils.resolve(null, "", "feishu", "oc_1", "ou_abc");
        String anon2 = GroupSpeakerLabelUtils.resolve(null, null, "feishu", "oc_1", "ou_abc");
        String anonOther = GroupSpeakerLabelUtils.resolve(null, null, "feishu", "oc_1", "ou_xyz");
        assertTrue(anon1.startsWith("群友#") && anon1.length() == 7);
        assertEquals(anon1, anon2);
        assertNotEquals(anon1, anonOther);

        assertEquals("帮我总结会议纪要", GroupSpeakerLabelUtils.stripLeadingSpeakerPrefix("[发言人: 群友#a3f9] 帮我总结会议纪要"));
    }

    @Test
    void shouldFormatAuthoritativeOutlineFromPptDeckAndTruncateGracefully() {
        PptOutlineDTO.SlideOutlineItem s1 = new PptOutlineDTO.SlideOutlineItem();
        s1.setPageIndex(1);
        s1.setTitle("封面：年度复盘");
        s1.setKeyPoints(List.of("核心增长 120%", "覆盖 5 大区域"));

        PptOutlineDTO outline = new PptOutlineDTO();
        outline.setTitle("年度复盘");
        outline.setSlides(List.of(s1));

        PptDeckPO deck = new PptDeckPO();
        deck.setTitle("年度复盘");
        deck.setOutlineJson(outline);

        String formatted = PptOutlineFormatter.formatForIm(deck);
        assertTrue(formatted.contains("年度复盘"));
        assertTrue(formatted.contains("主题：米白雅致"));
        assertTrue(formatted.contains("1. 封面：年度复盘"));
        assertTrue(formatted.contains("核心增长 120%"));
        assertTrue(formatted.contains("确认"));

        deck.setThemeId("dark");
        assertTrue(PptOutlineFormatter.formatForIm(deck).contains("主题：深蓝科技"));

        // 超长 25 页大纲应优雅截断且始终保留确认引导
        List<PptOutlineDTO.SlideOutlineItem> manySlides = new ArrayList<>();
        for (int i = 1; i <= 25; i++) {
            PptOutlineDTO.SlideOutlineItem item = new PptOutlineDTO.SlideOutlineItem();
            item.setPageIndex(i);
            item.setTitle("第 " + i + " 章：业务增长与指标拆解分析");
            item.setKeyPoints(List.of(
                    "非常详细的业务拆解要点一，包含多个维度的同比环比数据趋势分析说明内容",
                    "非常详细的业务拆解要点二，包含核心区域收入与利润率对比分析说明内容",
                    "非常详细的业务拆解要点三，包含下季度目标拆解与资源投入规划说明内容"));
            manySlides.add(item);
        }
        PptOutlineDTO bigOutline = new PptOutlineDTO();
        bigOutline.setTitle("超长汇报");
        bigOutline.setSlides(manySlides);
        PptDeckPO bigDeck = new PptDeckPO();
        bigDeck.setTitle("超长汇报");
        bigDeck.setOutlineJson(bigOutline);

        String truncated = PptOutlineFormatter.formatForIm(bigDeck);
        assertTrue(truncated.length() <= 1900);
        assertTrue(truncated.contains("确认"));
    }

    @Test
    void shouldIncludeCompactOutlineInToolResultAndInjectImHintInPptModeHandler() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        PptWorkflowService pptWorkflowService = Mockito.mock(PptWorkflowService.class);
        PptAgentToolFactory toolFactory = new PptAgentToolFactory(pptWorkflowService);
        PptModeHandler modeHandler = new PptModeHandler(
                Mockito.mock(HarnessAgentExecutor.class), toolFactory, pptWorkflowService, null);

        PptOutlineDTO.SlideOutlineItem s1 = new PptOutlineDTO.SlideOutlineItem();
        s1.setPageIndex(1);
        s1.setTitle("引言");
        s1.setKeyPoints(List.of("背景", "目标"));
        PptOutlineDTO outline = new PptOutlineDTO();
        outline.setTitle("AI 架构");
        outline.setSlides(List.of(s1));

        PptDeckVO vo = new PptDeckVO();
        vo.setId(7L);
        vo.setTitle("AI 架构");
        vo.setStatus("OUTLINE_DRAFT");
        vo.setStage("OUTLINE");
        vo.setOutline(outline);
        PptOutlineGenerateParam expectedParam = PptOutlineGenerateParam.builder()
                .userId(1L)
                .conversationId(10L)
                .turnId(20L)
                .topic("AI 架构")
                .attachmentIds(Collections.emptyList())
                .build();
        when(pptWorkflowService.generateOutline(eq(expectedParam), any(PptRunContext.class)))
                .thenReturn(vo);

        RuntimeContext rc = RuntimeContext.builder().userId("1").sessionId("chat-10").build();
        rc.put(TurnPptContext.class, new TurnPptContext(1L, 10L, 20L, Collections.emptyList(), null, new AtomicBoolean(false)));
        AgentTool outlineTool = toolFactory.createTools().get(0);
        ToolResultBlock res = outlineTool.callAsync(ToolCallParam.builder()
                .input(Map.of("topic", "AI 架构"))
                .runtimeContext(rc)
                .build()).block();

        assertNotNull(res);
        String jsonText = ((io.agentscope.core.message.TextBlock) res.getOutput().get(0)).getText();
        JsonNode node = mapper.readTree(jsonText);
        assertTrue(node.path("outline").isArray());
        assertEquals(1, node.path("outline").size());
        assertEquals("引言", node.path("outline").get(0).path("title").asText());
        assertEquals("背景", node.path("outline").get(0).path("keyPoints").get(0).asText());

        // 非 Web 渠道注入 <im_channel_hint>，Web 渠道不注入
        TurnExecutionContext imCtx = TurnExecutionContext.builder()
                .userId(1L).conversationId(10L).turnId(20L).sessionId("chat-10")
                .mode(AgentModeEnum.PPT).userContent("帮我做一份 PPT")
                .enableThinking(true).agentUserKey("1")
                .sourceChannel(ChannelTypeEnum.FEISHU).sourceScope(ChannelChatScopeEnum.DM).build();
        String imPrompt = modeHandler.buildEffectiveUserPrompt(imCtx);
        assertTrue(imPrompt.contains("<im_channel_hint>"));
        assertTrue(imPrompt.contains("generate_ppt_deck"));

        TurnExecutionContext webCtx = TurnExecutionContext.builder()
                .userId(1L).conversationId(10L).turnId(20L).sessionId("chat-10")
                .mode(AgentModeEnum.PPT).userContent("帮我做一份 PPT").build();
        String webPrompt = modeHandler.buildEffectiveUserPrompt(webCtx);
        assertFalse(webPrompt.contains("<im_channel_hint>"));
    }
}
