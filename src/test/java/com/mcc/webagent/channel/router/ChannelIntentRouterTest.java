package com.mcc.webagent.channel.router;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelIntentActionEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.enums.MessageRoleEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.param.ChannelIntentRouteParam;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * {@link ChannelIntentRouter} 轻量非思考意图路由器单元测试：
 * 覆盖推理参数、槽位回退、全新主题不污染旧任务、精准续接、自然语言发布、防幻觉校验、低置信度与超时降级。
 *
 * @author web-agent
 * @since 2026-12-05
 */
class ChannelIntentRouterTest {

    private ModelFactory modelFactory;
    private WebAgentProperties properties;
    private ObjectMapper jackson2;
    private Model mockModel;
    private ChannelIntentRouter router;

    @BeforeEach
    void setUp() {
        modelFactory = mock(ModelFactory.class);
        properties = new WebAgentProperties();
        properties.getChannel().getRouter().setEnabled(true);
        properties.getChannel().getRouter().setModelSlot("router");
        properties.getChannel().getRouter().setTimeoutSeconds(3);
        jackson2 = new ObjectMapper();
        mockModel = mock(Model.class);

        when(modelFactory.hasSlot("router")).thenReturn(true);
        when(modelFactory.getModel("router")).thenReturn(mockModel);

        router = new ChannelIntentRouter(modelFactory, properties, jackson2);
    }

    @Test
    void shouldUseNonThinkingZeroTemperatureOptionsAndFallbackSlotOrder() {
        // 1. 首选 router 槽位并校验 GenerateOptions
        stubModelText("{\"action\":\"DIRECT_CHAT\",\"targetTaskSeq\":null,\"confidence\":\"high\"}");
        ChannelIntentDecision d1 = router.route(ChannelIntentRouteParam.builder()
                .userText("大家午饭吃什么？")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .recentTrunkMessages(List.of(chatMsg(1L, MessageRoleEnum.USER, "上午评审结束了")))
                .recentTasks(List.of())
                .build());
        assertEquals(ChannelIntentActionEnum.DIRECT_CHAT, d1.action());

        ArgumentCaptor<GenerateOptions> optsCaptor = ArgumentCaptor.forClass(GenerateOptions.class);
        verify(mockModel).stream(anyList(), eq(List.of()), optsCaptor.capture());
        GenerateOptions opts = optsCaptor.getValue();
        assertEquals(0.0, opts.getTemperature());
        assertEquals(Boolean.FALSE, opts.getAdditionalBodyParams().get("enable_thinking"));
        assertEquals(Boolean.FALSE, opts.getAdditionalBodyParams().get("enable_search"));

        // 2. router 不可用 → 回退 memory
        Model memoryModel = mock(Model.class);
        when(modelFactory.hasSlot("router")).thenReturn(false);
        when(modelFactory.hasSlot("memory")).thenReturn(true);
        when(modelFactory.getModel("memory")).thenReturn(memoryModel);
        when(memoryModel.stream(anyList(), anyList(), any()))
                .thenReturn(textFlux("{\"action\":\"START_PPT\",\"targetTaskSeq\":null,\"confidence\":\"high\"}"));

        ChannelIntentDecision d2 = router.route(ChannelIntentRouteParam.builder()
                .userText("帮我做一份年度总结 PPT")
                .chatScope(ChannelChatScopeEnum.DM)
                .build());
        assertEquals(ChannelIntentActionEnum.START_PPT, d2.action());
        verify(modelFactory).getModel("memory");

        // 3. router 与 memory 均不可用 → 回退 chat
        Model chatModel = mock(Model.class);
        when(modelFactory.hasSlot("memory")).thenReturn(false);
        when(modelFactory.hasSlot("chat")).thenReturn(true);
        when(modelFactory.getModel("chat")).thenReturn(chatModel);
        when(chatModel.stream(anyList(), anyList(), any()))
                .thenReturn(textFlux("{\"action\":\"START_WEB_APP\",\"targetTaskSeq\":null,\"confidence\":\"high\"}"));

        ChannelIntentDecision d3 = router.route(ChannelIntentRouteParam.builder()
                .userText("帮我做一个活动报名页")
                .chatScope(ChannelChatScopeEnum.DM)
                .build());
        assertEquals(ChannelIntentActionEnum.START_WEB_APP, d3.action());
        verify(modelFactory).getModel("chat");
    }

    @Test
    void shouldRouteNewTopicPptWithoutTargetTaskSeq() {
        ChannelTaskPO coffeePpt = task(1, AgentModeEnum.PPT, "咖啡品牌发布会", ChannelTaskStatusEnum.READY);
        stubModelText("{\"action\":\"START_PPT\",\"targetTaskSeq\":1,\"confidence\":\"high\"}");

        ChannelIntentDecision decision = router.route(ChannelIntentRouteParam.builder()
                .userText("再帮我做一份四六级考试指导 PPT")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .recentTasks(List.of(coffeePpt))
                .build());

        assertEquals(ChannelIntentActionEnum.START_PPT, decision.action());
        assertNull(decision.targetTaskSeq(), "新建任务分支绝不可携带旧任务编号");
    }

    @Test
    void shouldRouteContinueExistingTaskAccurately() {
        ChannelTaskPO coffeePpt = task(1, AgentModeEnum.PPT, "咖啡品牌发布会", ChannelTaskStatusEnum.READY);
        ChannelTaskPO coffeeWeb = task(2, AgentModeEnum.WEB_APP, "咖啡品鉴报名页", ChannelTaskStatusEnum.PREVIEW);
        stubModelText("{\"action\":\"CONTINUE_TASK\",\"targetTaskSeq\":2,\"confidence\":\"high\"}");

        ChannelIntentDecision decision = router.route(ChannelIntentRouteParam.builder()
                .userText("把咖啡报名页的按钮改成暖橙色")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .recentTasks(List.of(coffeePpt, coffeeWeb))
                .build());

        assertEquals(ChannelIntentActionEnum.CONTINUE_TASK, decision.action());
        assertEquals(2, decision.targetTaskSeq());
    }

    @Test
    void shouldRouteNaturalLanguagePublishWebApp() {
        ChannelTaskPO coffeePpt = task(1, AgentModeEnum.PPT, "咖啡品牌发布会", ChannelTaskStatusEnum.READY);
        ChannelTaskPO coffeeWeb = task(2, AgentModeEnum.WEB_APP, "咖啡品鉴报名页", ChannelTaskStatusEnum.PREVIEW);
        stubModelText("{\"action\":\"PUBLISH_WEB_APP\",\"targetTaskSeq\":2,\"confidence\":\"high\"}");

        ChannelIntentDecision decision = router.route(ChannelIntentRouteParam.builder()
                .userText("把咖啡报名页发布一下")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .recentTasks(List.of(coffeePpt, coffeeWeb))
                .build());

        assertEquals(ChannelIntentActionEnum.PUBLISH_WEB_APP, decision.action());
        assertEquals(2, decision.targetTaskSeq());
    }

    @Test
    void shouldGuardAgainstHallucinatedTaskSeqAndWrongModePublish() {
        // 1. 幻觉编号 99 且无多个同类型候选 → 拦截降级 DIRECT_CHAT
        ChannelTaskPO coffeePpt = task(1, AgentModeEnum.PPT, "咖啡品牌发布会", ChannelTaskStatusEnum.READY);
        ChannelTaskPO coffeeWeb = task(2, AgentModeEnum.WEB_APP, "咖啡品鉴报名页", ChannelTaskStatusEnum.PREVIEW);
        stubModelText("{\"action\":\"CONTINUE_TASK\",\"targetTaskSeq\":99,\"confidence\":\"high\"}");

        ChannelIntentDecision d1 = router.route(ChannelIntentRouteParam.builder()
                .userText("改一下颜色")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .recentTasks(List.of(coffeePpt, coffeeWeb))
                .build());
        assertEquals(ChannelIntentActionEnum.DIRECT_CHAT, d1.action());
        assertNull(d1.targetTaskSeq());

        // 2. 幻觉编号 99 但存在多个同类型候选 (#1 PPT, #3 PPT) → 降级 CLARIFY([1, 3])
        ChannelTaskPO cetPpt = task(3, AgentModeEnum.PPT, "四六级考试指导", ChannelTaskStatusEnum.READY);
        stubModelText("{\"action\":\"CONTINUE_TASK\",\"targetTaskSeq\":99,\"confidence\":\"high\"}");

        ChannelIntentDecision d2 = router.route(ChannelIntentRouteParam.builder()
                .userText("把 PPT 换个深蓝科技主题")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .recentTasks(List.of(coffeePpt, coffeeWeb, cetPpt))
                .build());
        assertEquals(ChannelIntentActionEnum.CLARIFY, d2.action());
        assertEquals(List.of(1, 3), d2.clarifyCandidateSeqs());

        // 3. PUBLISH_WEB_APP 误指 PPT 任务 #1 → 校验 mode 失败，拦截降级 DIRECT_CHAT
        stubModelText("{\"action\":\"PUBLISH_WEB_APP\",\"targetTaskSeq\":1,\"confidence\":\"high\"}");
        ChannelIntentDecision d3 = router.route(ChannelIntentRouteParam.builder()
                .userText("发布这个")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .recentTasks(List.of(coffeePpt))
                .build());
        assertEquals(ChannelIntentActionEnum.DIRECT_CHAT, d3.action());
    }

    @Test
    void shouldPreserveValidClarifyAndDowngradeLowConfidenceStartAction() {
        ChannelTaskPO coffeePpt = task(1, AgentModeEnum.PPT, "咖啡品牌发布会", ChannelTaskStatusEnum.READY);
        ChannelTaskPO cetPpt = task(3, AgentModeEnum.PPT, "四六级考试指导", ChannelTaskStatusEnum.READY);

        // 1. 合法 CLARIFY 保留候选列表与反问文案（自动剔除不存在的 99）
        stubModelText("{\"action\":\"CLARIFY\",\"targetTaskSeq\":null,\"confidence\":\"medium\","
                + "\"clarifyCandidates\":[1,3,99],\"clarifyQuestion\":\"请问你想修改哪一份 PPT？\"}");
        ChannelIntentDecision clarify = router.route(ChannelIntentRouteParam.builder()
                .userText("把刚才那份 PPT 换个主题")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .recentTasks(List.of(coffeePpt, cetPpt))
                .build());
        assertEquals(ChannelIntentActionEnum.CLARIFY, clarify.action());
        assertEquals(List.of(1, 3), clarify.clarifyCandidateSeqs());
        assertEquals("请问你想修改哪一份 PPT？", clarify.clarifyQuestion());

        // 2. 低置信度 START_PPT → 保守退回 DIRECT_CHAT
        stubModelText("{\"action\":\"START_PPT\",\"targetTaskSeq\":null,\"confidence\":\"low\"}");
        ChannelIntentDecision lowConf = router.route(ChannelIntentRouteParam.builder()
                .userText("PPT 一般做几页比较好？")
                .chatScope(ChannelChatScopeEnum.DM)
                .recentTasks(List.of(coffeePpt))
                .build());
        assertEquals(ChannelIntentActionEnum.DIRECT_CHAT, lowConf.action());
    }

    @Test
    void shouldStripMarkdownCodeFenceAndGracefullyFallbackOnBadJsonOrTimeout() {
        // 1. 宽容剥离 Markdown ```json ... ``` 围栏（含流式多段拼接）
        when(mockModel.stream(anyList(), anyList(), any())).thenReturn(Flux.just(
                chatResp("```json\n{\"action\":\"START_PPT\","),
                chatResp("\"targetTaskSeq\":null,\"confidence\":\"high\"}\n```")));
        ChannelIntentDecision fenced = router.route(ChannelIntentRouteParam.builder()
                .userText("做份新品发布会 PPT")
                .chatScope(ChannelChatScopeEnum.DM)
                .build());
        assertEquals(ChannelIntentActionEnum.START_PPT, fenced.action());

        // 2. 非法非 JSON 文本 → 安全降级 DIRECT_CHAT
        stubModelText("我觉得用户只是在闲聊，不是要新建任务。");
        ChannelIntentDecision badJson = router.route(ChannelIntentRouteParam.builder()
                .userText("随便聊聊")
                .chatScope(ChannelChatScopeEnum.DM)
                .build());
        assertEquals(ChannelIntentActionEnum.DIRECT_CHAT, badJson.action());

        // 3. 模型流抛出网络异常 → 安全降级 DIRECT_CHAT
        when(mockModel.stream(anyList(), anyList(), any()))
                .thenReturn(Flux.error(new RuntimeException("upstream 502")));
        ChannelIntentDecision errored = router.route(ChannelIntentRouteParam.builder()
                .userText("做份 PPT")
                .chatScope(ChannelChatScopeEnum.DM)
                .build());
        assertEquals(ChannelIntentActionEnum.DIRECT_CHAT, errored.action());

        // 4. 模型响应超时 → 在 timeoutSeconds 内中止并降级 DIRECT_CHAT
        properties.getChannel().getRouter().setTimeoutSeconds(1);
        when(mockModel.stream(anyList(), anyList(), any()))
                .thenReturn(Flux.<ChatResponse>never().delayElements(Duration.ofSeconds(10)));
        ChannelIntentDecision timedOut = router.route(ChannelIntentRouteParam.builder()
                .userText("帮我做个网站")
                .chatScope(ChannelChatScopeEnum.DM)
                .build());
        assertEquals(ChannelIntentActionEnum.DIRECT_CHAT, timedOut.action());
    }

    private void stubModelText(String text) {
        when(mockModel.stream(anyList(), anyList(), any())).thenReturn(textFlux(text));
    }

    private static Flux<ChatResponse> textFlux(String text) {
        return Flux.just(chatResp(text));
    }

    private static ChatResponse chatResp(String text) {
        return ChatResponse.builder()
                .content(List.of(TextBlock.builder().text(text).build()))
                .build();
    }

    private static ChannelTaskPO task(int seq, AgentModeEnum mode, String title, ChannelTaskStatusEnum status) {
        ChannelTaskPO po = new ChannelTaskPO();
        po.setId((long) seq * 10);
        po.setTaskSeq(seq);
        po.setMode(mode.getCode());
        po.setTitle(title);
        po.setStatus(status.getCode());
        po.setConversationId(100L + seq);
        po.setArchived(Boolean.FALSE);
        return po;
    }

    private static ChatMessagePO chatMsg(Long id, MessageRoleEnum role, String text) {
        ChatMessagePO msg = new ChatMessagePO();
        msg.setId(id);
        msg.setRole(role.getCode());
        msg.setTextPreview(text);
        return msg;
    }
}
