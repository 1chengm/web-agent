package com.mcc.webagent.channel.router;

import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.manager.SkillRepositoryManager;
import io.agentscope.core.skill.AgentSkill;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelRouteActionEnum;
import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.param.ChannelRouteParam;
import com.mcc.webagent.model.po.ChannelTaskEventPO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

/**
 * {@link ChannelRouter} 单元测试：覆盖 7 个扁平一级指令、显式 {@code #编号}（含 {@code #2 发布} 防误重建）、
 * 唯一近期大纲精确确认、Slow Path 轻量非思考模型调用与防幻觉硬校验及 {@code matchClarifyCandidate}。
 *
 * @author web-agent
 * @since 2026-12-06
 */
class ChannelRouterTest {

    private ModelFactory modelFactory;
    private Model mockModel;
    private WebAgentProperties properties;
    private SkillRepositoryManager skillRepositoryManager;
    private ChannelRouter router;

    @BeforeEach
    void setUp() {
        modelFactory = mock(ModelFactory.class);
        mockModel = mock(Model.class);
        properties = new WebAgentProperties();
        properties.getChannel().getRouter().setEnabled(true);
        properties.getChannel().getRouter().setModelSlot("router");
        properties.getChannel().getRouter().setTimeoutSeconds(2);

        when(modelFactory.resolveFirstAvailable(any(String[].class)))
                .thenReturn(java.util.Optional.of(new ModelFactory.ResolvedModel(null, "router", "router-model", mockModel)));

        skillRepositoryManager = mock(SkillRepositoryManager.class);
        when(skillRepositoryManager.listEnabledSkills()).thenReturn(List.of());

        router = new ChannelRouter(modelFactory, properties, skillRepositoryManager);
    }

    @Test
    void parseQuickCommandShouldRecognizeEmptyBindAndHelpOnly() {
        assertEquals(ChannelRouteActionEnum.HELP, router.parseQuickCommand("").action());
        assertEquals(ChannelRouteActionEnum.HELP, router.parseQuickCommand("   ").action());
        assertEquals(ChannelRouteActionEnum.HELP, router.parseQuickCommand("/help").action());

        ChannelRouteDecision bind = router.parseQuickCommand("/bind   A7K9P2M4 ");
        assertNotNull(bind);
        assertEquals(ChannelRouteActionEnum.BIND, bind.action());
        assertEquals("A7K9P2M4", bind.argument());

        assertNull(router.parseQuickCommand("/ppt 咖啡发布会"));
        assertNull(router.parseQuickCommand("帮助"));
    }

    @Test
    void flatSevenSlashCommandsShouldRouteInZeroMsWithoutCallingLlm() {
        assertEquals(ChannelRouteActionEnum.NEW_CHAT,
                route("/new", ChannelChatScopeEnum.DM, true, List.of()).action());
        assertEquals(ChannelRouteActionEnum.LIST_TASKS,
                route("/tasks", ChannelChatScopeEnum.GROUP, true, List.of()).action());

        ChannelRouteDecision ppt = route("/ppt 2026 年度总结", ChannelChatScopeEnum.DM, true, List.of());
        assertEquals(ChannelRouteActionEnum.START_PPT, ppt.action());
        assertEquals("2026 年度总结", ppt.argument());

        ChannelRouteDecision taskCmd = route("/task 极简咖啡店官网", ChannelChatScopeEnum.DM, true, List.of());
        assertEquals(ChannelRouteActionEnum.START_TASK, taskCmd.action());
        assertEquals("极简咖啡店官网", taskCmd.argument());

        ChannelRouteDecision pubDefault = route("/publish", ChannelChatScopeEnum.DM, true, List.of());
        assertEquals(ChannelRouteActionEnum.PUBLISH_WEB_APP, pubDefault.action());
        assertNull(pubDefault.targetTaskSeq());
        assertEquals("", pubDefault.argument());

        ChannelRouteDecision pubHashSeq = route("/publish #2", ChannelChatScopeEnum.DM, true, List.of());
        assertEquals(ChannelRouteActionEnum.PUBLISH_WEB_APP, pubHashSeq.action());
        assertEquals(2, pubHashSeq.targetTaskSeq());

        ChannelRouteDecision pubBareSeq = route("/publish 3", ChannelChatScopeEnum.DM, true, List.of());
        assertEquals(ChannelRouteActionEnum.PUBLISH_WEB_APP, pubBareSeq.action());
        assertEquals(3, pubBareSeq.targetTaskSeq());

        // /task 后整体作为任务需求透传；已移除 /web 指令（走普通文本路由，不再 0ms 识别）
        ChannelRouteDecision taskArg = route("/task publish 做一个博客", ChannelChatScopeEnum.DM, true, List.of());
        assertEquals(ChannelRouteActionEnum.START_TASK, taskArg.action());
        assertEquals("publish 做一个博客", taskArg.argument());

        verifyNoInteractions(mockModel);
    }

    @Test
    void leadingTaskSeqShouldHandleContinueBareHintAndShortPublishIntentForPreviewTaskOnly() {
        List<ChannelTaskPO> tasks = List.of(
                task(1, AgentModeEnum.PPT, "咖啡品牌发布会", ChannelTaskStatusEnum.READY),
                task(2, AgentModeEnum.TASK, "咖啡活动报名页", ChannelTaskStatusEnum.PREVIEW),
                task(3, AgentModeEnum.TASK, "销售数据分析脚本", ChannelTaskStatusEnum.READY));

        // #2 发布 / #2 上线 指向有网页预览的 TASK(PREVIEW) 时直接路由 PUBLISH_WEB_APP，防止误触发耗时重建
        ChannelRouteDecision pub1 = route("#2 发布", ChannelChatScopeEnum.DM, true, tasks);
        assertEquals(ChannelRouteActionEnum.PUBLISH_WEB_APP, pub1.action());
        assertEquals(2, pub1.targetTaskSeq());

        ChannelRouteDecision pub2 = route("#2 帮我上线", ChannelChatScopeEnum.DM, true, tasks);
        assertEquals(ChannelRouteActionEnum.PUBLISH_WEB_APP, pub2.action());
        assertEquals(2, pub2.targetTaskSeq());

        // #3 发布 指向纯脚本/文件类 TASK(READY，无网站预览) → 走 CONTINUE_TASK，绝不误路由 PUBLISH_WEB_APP
        ChannelRouteDecision scriptTaskHash = route("#3 发布", ChannelChatScopeEnum.DM, true, tasks);
        assertEquals(ChannelRouteActionEnum.CONTINUE_TASK, scriptTaskHash.action());
        assertEquals(3, scriptTaskHash.targetTaskSeq());

        // #2 改发布按钮 包含修改语义 → 仍走 CONTINUE_TASK
        ChannelRouteDecision editPublishBtn = route("#2 改发布按钮", ChannelChatScopeEnum.DM, true, tasks);
        assertEquals(ChannelRouteActionEnum.CONTINUE_TASK, editPublishBtn.action());
        assertEquals(2, editPublishBtn.targetTaskSeq());
        assertEquals("改发布按钮", editPublishBtn.argument());

        // #1 发布 指向 PPT（非 TASK）→ 走 CONTINUE_TASK，绝不误路由 PUBLISH_WEB_APP
        ChannelRouteDecision pptHash = route("#1 发布", ChannelChatScopeEnum.DM, true, tasks);
        assertEquals(ChannelRouteActionEnum.CONTINUE_TASK, pptHash.action());
        assertEquals(1, pptHash.targetTaskSeq());

        // 裸 #2 → CONTINUE_TASK 且 argument 为空串（交由上层回复用法指引）
        ChannelRouteDecision bareSeq = route("#2", ChannelChatScopeEnum.DM, true, tasks);
        assertEquals(ChannelRouteActionEnum.CONTINUE_TASK, bareSeq.action());
        assertEquals(2, bareSeq.targetTaskSeq());
        assertEquals("", bareSeq.argument());

        verifyNoInteractions(mockModel);
    }

    @Test
    void uniqueRecentOutlineDraftShouldFastConfirmExactTokensOnly() {
        ChannelTaskPO outline = task(4, AgentModeEnum.PPT, "Q4 汇报", ChannelTaskStatusEnum.OUTLINE_DRAFT);
        outline.setUpdatedAt(OffsetDateTime.now().minusMinutes(3));

        ChannelRouteDecision confirm = route("确认！", ChannelChatScopeEnum.DM, true, List.of(outline));
        assertEquals(ChannelRouteActionEnum.CONTINUE_TASK, confirm.action());
        assertEquals(4, confirm.targetTaskSeq());

        ChannelRouteDecision ok = route("OK", ChannelChatScopeEnum.DM, true, List.of(outline));
        assertEquals(ChannelRouteActionEnum.CONTINUE_TASK, ok.action());
        assertEquals(4, ok.targetTaskSeq());

        verifyNoInteractions(mockModel);

        // 存在 2 个大纲草稿时不触发 0ms 抢占（避免歧义），allowLlmRouter=false 时安全走 DIRECT_CHAT
        ChannelTaskPO outline2 = task(5, AgentModeEnum.PPT, "年度总结", ChannelTaskStatusEnum.OUTLINE_DRAFT);
        outline2.setUpdatedAt(OffsetDateTime.now().minusMinutes(1));
        ChannelRouteDecision ambiguous = route("确认", ChannelChatScopeEnum.DM, false, List.of(outline, outline2));
        assertEquals(ChannelRouteActionEnum.DIRECT_CHAT, ambiguous.action());
    }

    @Test
    @SuppressWarnings("unchecked")
    void llmRouterShouldDisableThinkingAndSearchUseCentralPromptAndFallbackSlot() {
        when(modelFactory.resolveFirstAvailable(any(String[].class)))
                .thenReturn(java.util.Optional.of(new ModelFactory.ResolvedModel(
                        com.mcc.webagent.common.enums.ModelSlotEnum.MEMORY, "memory", "memory-model", mockModel)));

        stubModelJson("{\"action\":\"START_PPT\",\"targetTaskSeq\":null,\"confidence\":\"high\",\"clarifyCandidates\":[],\"clarifyQuestion\":null}");

        ChannelRouteDecision decision = route(
                "帮我做一份关于咖啡品牌发布会的 PPT", ChannelChatScopeEnum.GROUP, true, List.of());

        assertEquals(ChannelRouteActionEnum.START_PPT, decision.action());
        assertEquals("帮我做一份关于咖啡品牌发布会的 PPT", decision.argument());

        ArgumentCaptor<List<Msg>> msgsCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<GenerateOptions> optCaptor = ArgumentCaptor.forClass(GenerateOptions.class);
        verify(mockModel).stream(msgsCaptor.capture(), anyList(), optCaptor.capture());

        assertEquals(AgentPromptConstant.CHANNEL_ROUTER_SYSTEM_PROMPT, msgsCaptor.getValue().get(0).getTextContent());
        GenerateOptions opts = optCaptor.getValue();
        assertEquals(0.0, opts.getTemperature());
        assertEquals(Boolean.FALSE, opts.getAdditionalBodyParams().get("enable_thinking"));
        assertEquals(Boolean.FALSE, opts.getAdditionalBodyParams().get("enable_search"));
    }

    @Test
    void llmGuardrailsShouldBlockPptAndNonSiteTaskPublishHallucinationAndHandleClarifyAction() {
        ChannelTaskPO ppt1 = task(1, AgentModeEnum.PPT, "咖啡品牌发布会", ChannelTaskStatusEnum.READY);
        ChannelTaskPO siteTask2 = task(2, AgentModeEnum.TASK, "咖啡店官网", ChannelTaskStatusEnum.PREVIEW);
        ChannelTaskPO siteTask3 = task(3, AgentModeEnum.TASK, "活动报名页", ChannelTaskStatusEnum.PUBLISHED);
        ChannelTaskPO scriptTask4 = task(4, AgentModeEnum.TASK, "营收数据清洗", ChannelTaskStatusEnum.READY);

        // 1. 仅 PPT 或纯脚本 TASK 存在时 LLM 幻觉输出 PUBLISH_WEB_APP → 硬校验拦截并降级 DIRECT_CHAT
        stubModelJson("{\"action\":\"PUBLISH_WEB_APP\",\"targetTaskSeq\":1,\"confidence\":\"high\"}");
        ChannelRouteDecision blockedSinglePpt = route("帮我发布", ChannelChatScopeEnum.DM, true, List.of(ppt1));
        assertEquals(ChannelRouteActionEnum.DIRECT_CHAT, blockedSinglePpt.action());

        stubModelJson("{\"action\":\"PUBLISH_WEB_APP\",\"targetTaskSeq\":4,\"confidence\":\"high\"}");
        ChannelRouteDecision blockedScriptTask = route("帮我发布一下", ChannelChatScopeEnum.DM, true, List.of(scriptTask4));
        assertEquals(ChannelRouteActionEnum.DIRECT_CHAT, blockedScriptTask.action());

        // 2. 1 个 PPT + 1 个可发布网页 TASK，LLM 幻觉指向 PPT #1 → 绝不强行误发 #2，降级 DIRECT_CHAT
        stubModelJson("{\"action\":\"PUBLISH_WEB_APP\",\"targetTaskSeq\":1,\"confidence\":\"high\"}");
        ChannelRouteDecision blockedWrongSeq = route("把咖啡发布会发出去", ChannelChatScopeEnum.DM, true, List.of(ppt1, siteTask2));
        assertEquals(ChannelRouteActionEnum.DIRECT_CHAT, blockedWrongSeq.action());

        // 3. 1 个 PPT + 1 个纯脚本 TASK + 1 个网页预览 TASK，LLM 未给编号(null) → 恰好 1 个可发布网页任务时自动命中 #2
        stubModelJson("{\"action\":\"PUBLISH_WEB_APP\",\"targetTaskSeq\":null,\"confidence\":\"high\"}");
        ChannelRouteDecision autoHitSingleWeb = route("帮我发布一下网页", ChannelChatScopeEnum.DM, true, List.of(ppt1, scriptTask4, siteTask2));
        assertEquals(ChannelRouteActionEnum.PUBLISH_WEB_APP, autoHitSingleWeb.action());
        assertEquals(2, autoHitSingleWeb.targetTaskSeq());

        // 4. 2 个可发布网页 TASK，LLM 未给编号 → 降级 CLARIFY 且 clarifyAction=PUBLISH_WEB_APP
        stubModelJson("{\"action\":\"PUBLISH_WEB_APP\",\"targetTaskSeq\":null,\"confidence\":\"high\"}");
        ChannelRouteDecision multiWebClarify = route("帮我发布", ChannelChatScopeEnum.DM, true, List.of(siteTask2, siteTask3, scriptTask4));
        assertEquals(ChannelRouteActionEnum.CLARIFY, multiWebClarify.action());
        assertEquals(List.of(2, 3), multiWebClarify.clarifyCandidates());
        assertEquals(ChannelRouteActionEnum.PUBLISH_WEB_APP, multiWebClarify.clarifyAction());

        // 5. LLM 直接输出 CLARIFY + clarifyAction=PUBLISH_WEB_APP → 原样透传
        stubModelJson("{\"action\":\"CLARIFY\",\"targetTaskSeq\":null,\"confidence\":\"medium\",\"clarifyCandidates\":[2,3],\"clarifyQuestion\":\"请问你想发布哪一个网页？\",\"clarifyAction\":\"PUBLISH_WEB_APP\"}");
        ChannelRouteDecision llmClarifyPub = route("把那个站上线", ChannelChatScopeEnum.DM, true, List.of(siteTask2, siteTask3));
        assertEquals(ChannelRouteActionEnum.CLARIFY, llmClarifyPub.action());
        assertEquals(List.of(2, 3), llmClarifyPub.clarifyCandidates());
        assertEquals(ChannelRouteActionEnum.PUBLISH_WEB_APP, llmClarifyPub.clarifyAction());
        assertEquals("请问你想发布哪一个网页？", llmClarifyPub.clarifyQuestion());

        // 6. CONTINUE_TASK 幻觉不存在编号 → 直接降级 DIRECT_CHAT（不再靠关键词二次猜测）
        stubModelJson("{\"action\":\"CONTINUE_TASK\",\"targetTaskSeq\":99,\"confidence\":\"high\"}");
        ChannelRouteDecision badContinue = route("改一下第 3 页", ChannelChatScopeEnum.DM, true, List.of(ppt1));
        assertEquals(ChannelRouteActionEnum.DIRECT_CHAT, badContinue.action());
    }

    @Test
    void lowConfidenceBadJsonAndTimeoutShouldSafelyDegradeToDirectChat() {
        stubModelJson("{\"action\":\"START_TASK\",\"confidence\":\"low\"}");
        assertEquals(ChannelRouteActionEnum.DIRECT_CHAT,
                route("也许可以弄个页面", ChannelChatScopeEnum.DM, true, List.of()).action());

        stubModelJson("not valid json");
        assertEquals(ChannelRouteActionEnum.DIRECT_CHAT,
                route("随便聊聊", ChannelChatScopeEnum.DM, true, List.of()).action());

        properties.getChannel().getRouter().setTimeoutSeconds(1);
        when(mockModel.stream(anyList(), anyList(), any(GenerateOptions.class)))
                .thenReturn(Flux.<ChatResponse>never().delayElements(Duration.ofSeconds(5)));
        assertEquals(ChannelRouteActionEnum.DIRECT_CHAT,
                route("帮我做 PPT", ChannelChatScopeEnum.DM, true, List.of()).action());
    }

    @Test
    void stopCommandsLeadingSeqStopAndLlmStopGuardrailsShouldWorkCleanly() {
        ChannelTaskPO pptRunning = task(1, AgentModeEnum.PPT, "品牌发布会", ChannelTaskStatusEnum.RUNNING);
        ChannelTaskPO webRunning = task(2, AgentModeEnum.TASK, "咖啡店官网", ChannelTaskStatusEnum.RUNNING);
        ChannelTaskPO readyTask = task(3, AgentModeEnum.PPT, "季度复盘", ChannelTaskStatusEnum.READY);
        List<ChannelTaskPO> twoRunning = List.of(pptRunning, webRunning, readyTask);

        // 1. 0ms 扁平 /stop 指令
        ChannelRouteDecision stopDefault = route("/stop", ChannelChatScopeEnum.DM, true, twoRunning);
        assertEquals(ChannelRouteActionEnum.STOP_TASK, stopDefault.action());
        assertNull(stopDefault.targetTaskSeq());

        ChannelRouteDecision stopHash = route("/stop #1", ChannelChatScopeEnum.DM, true, twoRunning);
        assertEquals(ChannelRouteActionEnum.STOP_TASK, stopHash.action());
        assertEquals(1, stopHash.targetTaskSeq());

        ChannelRouteDecision stopBare = route("/stop 2", ChannelChatScopeEnum.DM, true, twoRunning);
        assertEquals(ChannelRouteActionEnum.STOP_TASK, stopBare.action());
        assertEquals(2, stopBare.targetTaskSeq());

        // 2. 0ms 行首 #seq 短停止意图（不误触发 CONTINUE_TASK），但包含编辑词时仍走 CONTINUE_TASK
        ChannelRouteDecision hashStop = route("#1 关掉", ChannelChatScopeEnum.DM, true, twoRunning);
        assertEquals(ChannelRouteActionEnum.STOP_TASK, hashStop.action());
        assertEquals(1, hashStop.targetTaskSeq());

        ChannelRouteDecision hashCancel = route("#2 暂停", ChannelChatScopeEnum.DM, true, twoRunning);
        assertEquals(ChannelRouteActionEnum.STOP_TASK, hashCancel.action());
        assertEquals(2, hashCancel.targetTaskSeq());

        ChannelRouteDecision hashEditCloseBtn = route("#2 改关闭按钮", ChannelChatScopeEnum.DM, true, twoRunning);
        assertEquals(ChannelRouteActionEnum.CONTINUE_TASK, hashEditCloseBtn.action());
        assertEquals(2, hashEditCloseBtn.targetTaskSeq());

        verifyNoInteractions(mockModel);

        // 3. LLM STOP_TASK：指明存在编号直接命中；未指明编号时 1 个 RUNNING 自动命中，≥2 个 RUNNING 降级 CLARIFY(STOP_TASK)，0 个 RUNNING 返回 STOP_TASK(null)
        stubModelJson("{\"action\":\"STOP_TASK\",\"targetTaskSeq\":1,\"confidence\":\"high\"}");
        ChannelRouteDecision llmStop1 = route("我已经确认了，把任务1关掉", ChannelChatScopeEnum.DM, true, twoRunning);
        assertEquals(ChannelRouteActionEnum.STOP_TASK, llmStop1.action());
        assertEquals(1, llmStop1.targetTaskSeq());

        stubModelJson("{\"action\":\"STOP_TASK\",\"targetTaskSeq\":null,\"confidence\":\"high\"}");
        ChannelRouteDecision llmStopSingle = route("别做了停掉吧", ChannelChatScopeEnum.DM, true, List.of(pptRunning, readyTask));
        assertEquals(ChannelRouteActionEnum.STOP_TASK, llmStopSingle.action());
        assertEquals(1, llmStopSingle.targetTaskSeq());

        stubModelJson("{\"action\":\"STOP_TASK\",\"targetTaskSeq\":null,\"confidence\":\"high\"}");
        ChannelRouteDecision llmStopMulti = route("帮我停一下", ChannelChatScopeEnum.DM, true, twoRunning);
        assertEquals(ChannelRouteActionEnum.CLARIFY, llmStopMulti.action());
        assertEquals(List.of(1, 2), llmStopMulti.clarifyCandidates());
        assertEquals(ChannelRouteActionEnum.STOP_TASK, llmStopMulti.clarifyAction());

        stubModelJson("{\"action\":\"STOP_TASK\",\"targetTaskSeq\":null,\"confidence\":\"high\"}");
        ChannelRouteDecision llmStopNone = route("停掉任务", ChannelChatScopeEnum.DM, true, List.of(readyTask));
        assertEquals(ChannelRouteActionEnum.STOP_TASK, llmStopNone.action());
        assertNull(llmStopNone.targetTaskSeq());

        // 4. 进度查询直通 DIRECT_CHAT（并校验提示词中显式包含 STOP_TASK 与进度查询规则）
        stubModelJson("{\"action\":\"DIRECT_CHAT\",\"targetTaskSeq\":null,\"confidence\":\"high\"}");
        ChannelRouteDecision progressQuery = route("PPT 做到哪了怎么还没好？", ChannelChatScopeEnum.DM, true, twoRunning);
        assertEquals(ChannelRouteActionEnum.DIRECT_CHAT, progressQuery.action());
        assertTrue(AgentPromptConstant.CHANNEL_ROUTER_SYSTEM_PROMPT.contains("STOP_TASK"));
        assertTrue(AgentPromptConstant.CHANNEL_ROUTER_SYSTEM_PROMPT.contains("查询任务进度"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void llmRouterShouldInjectRecentBranchActivityIntoUserPrompt() {
        ChannelTaskPO ppt = task(1, AgentModeEnum.PPT, "品牌发布会", ChannelTaskStatusEnum.READY);
        ChannelTaskEventPO ev = new ChannelTaskEventPO();
        ev.setTaskSeq(1);
        ev.setMode(AgentModeEnum.PPT.getCode());
        ev.setEventType(ChannelTaskEventTypeEnum.PPT_READY.getCode());
        ev.setSummary("已完成 20 页 PPTX 导出（配图 10/10）");
        ev.setCreatedAt(OffsetDateTime.now());

        stubModelJson("{\"action\":\"DIRECT_CHAT\",\"targetTaskSeq\":null,\"confidence\":\"high\"}");
        ChannelRouteDecision decision = router.route(ChannelRouteParam.builder()
                .rawText("刚才让我改的那几页配图都弄好了吗？")
                .scope(ChannelChatScopeEnum.DM)
                .allowLlmRouter(true)
                .recentTasks(List.of(ppt))
                .recentEvents(List.of(ev))
                .build());

        assertEquals(ChannelRouteActionEnum.DIRECT_CHAT, decision.action());
        ArgumentCaptor<List<Msg>> msgsCaptor = ArgumentCaptor.forClass(List.class);
        verify(mockModel).stream(msgsCaptor.capture(), anyList(), any(GenerateOptions.class));
        String userPrompt = msgsCaptor.getValue().get(1).getTextContent();
        assertTrue(userPrompt.contains("近期分支活动"));
        assertTrue(userPrompt.contains("#1(PPT) PPT就绪：已完成 20 页 PPTX 导出（配图 10/10）"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void llmRouterShouldInjectAvailableSkillsAndAttachedFilesIntoUserPrompt() {
        when(skillRepositoryManager.listEnabledSkills()).thenReturn(List.of(
                AgentSkill.builder()
                        .name("csv-analyzer")
                        .description("分析 CSV 数据并生成图表报告")
                        .skillContent("# CSV")
                        .build()));
        stubModelJson("{\"action\":\"START_TASK\",\"targetTaskSeq\":null,\"confidence\":\"high\"}");

        ChannelRouteDecision decision = router.route(ChannelRouteParam.builder()
                .rawText("帮我分析这份销售数据并画图")
                .scope(ChannelChatScopeEnum.DM)
                .allowLlmRouter(true)
                .attachedFilenames(List.of("sales_q4.csv"))
                .build());

        assertEquals(ChannelRouteActionEnum.START_TASK, decision.action());
        ArgumentCaptor<List<Msg>> msgsCaptor = ArgumentCaptor.forClass(List.class);
        verify(mockModel).stream(msgsCaptor.capture(), anyList(), any(GenerateOptions.class));
        String userPrompt = msgsCaptor.getValue().get(1).getTextContent();
        assertTrue(userPrompt.contains("<available_skills>"));
        assertTrue(userPrompt.contains("csv-analyzer"));
        assertTrue(userPrompt.contains("<attached_files>"));
        assertTrue(userPrompt.contains("sales_q4.csv"));
    }

    private ChannelRouteDecision route(
            String rawText, ChannelChatScopeEnum scope, boolean allowLlmRouter, List<ChannelTaskPO> recentTasks) {
        return router.route(ChannelRouteParam.builder()
                .rawText(rawText)
                .scope(scope)
                .allowLlmRouter(allowLlmRouter)
                .recentTasks(recentTasks)
                .build());
    }

    @Test
    void matchClarifyCandidateShouldSupportSeqAndUniqueTitleKeyword() {
        List<ChannelTaskPO> tasks = List.of(
                task(1, AgentModeEnum.PPT, "咖啡品牌发布会", ChannelTaskStatusEnum.READY),
                task(3, AgentModeEnum.PPT, "四六级英语复习计划", ChannelTaskStatusEnum.READY));

        assertEquals(1, ChannelRouter.matchClarifyCandidate("#1", List.of(1, 3), tasks));
        assertEquals(3, ChannelRouter.matchClarifyCandidate("3", List.of(1, 3), tasks));
        assertEquals(3, ChannelRouter.matchClarifyCandidate("第 3 个", List.of(1, 3), tasks));
        assertEquals(1, ChannelRouter.matchClarifyCandidate("咖啡", List.of(1, 3), tasks));
        assertNull(ChannelRouter.matchClarifyCandidate("#2", List.of(1, 3), tasks));
    }

    private void stubModelJson(String json) {
        ChatResponse response = ChatResponse.builder()
                .content(List.of(TextBlock.builder().text(json).build()))
                .build();
        when(mockModel.stream(anyList(), anyList(), any(GenerateOptions.class)))
                .thenReturn(Flux.just(response));
    }

    private static ChannelTaskPO task(int seq, AgentModeEnum mode, String title, ChannelTaskStatusEnum status) {
        ChannelTaskPO po = new ChannelTaskPO();
        po.setId((long) seq);
        po.setTaskSeq(seq);
        po.setMode(mode.getCode());
        po.setTitle(title);
        po.setStatus(status.getCode());
        po.setArchived(Boolean.FALSE);
        po.setUpdatedAt(OffsetDateTime.now());
        return po;
    }
}
