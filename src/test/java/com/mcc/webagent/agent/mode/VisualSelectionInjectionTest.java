package com.mcc.webagent.agent.mode;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.SharedUserMemoryStore;
import com.mcc.webagent.agent.builder.BuildAndPreviewSiteTool;
import com.mcc.webagent.agent.builder.impl.WebBuilderServiceImpl;
import com.mcc.webagent.agent.config.ModelFactory;
import com.mcc.webagent.agent.ppt.PptAgentToolFactory;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.AgentStateManager;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.manager.VisualSelectionContextManager;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.dto.VisualSelectionDTO;
import com.mcc.webagent.model.param.SiteFileQueryParam;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.request.EditLastTurnRequest;
import com.mcc.webagent.model.request.SubmitTurnRequest;
import com.mcc.webagent.model.vo.PptDeckVO;
import com.mcc.webagent.model.vo.SiteFileContentVO;
import com.mcc.webagent.service.ConversationService;
import com.mcc.webagent.service.PptService;
import com.mcc.webagent.service.SiteCodeService;
import com.mcc.webagent.service.SiteService;
import com.mcc.webagent.service.TurnEventService;
import com.mcc.webagent.service.impl.TurnServiceImpl;
import io.agentscope.harness.agent.DistributedStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VisualSelectionInjectionTest {

    private ObjectMapper objectMapper;
    private SiteCodeService siteCodeService;
    private SiteService siteService;
    private PptService pptService;
    private VisualSelectionContextManager selectionContextManager;
    private ConversationService conversationService;
    private AgentModeRegistry modeRegistry;
    private AgentModeHandler webAppHandler;
    private ModelFactory modelFactory;
    private TurnEventService turnEventService;
    private TurnPersistenceManager persistenceManager;
    private AgentStateManager agentStateManager;
    private ExecutorService turnExecutor;
    private TurnServiceImpl turnService;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        siteCodeService = Mockito.mock(SiteCodeService.class);
        siteService = Mockito.mock(SiteService.class);
        pptService = Mockito.mock(PptService.class);
        selectionContextManager = new VisualSelectionContextManager(
                siteCodeService, siteService, pptService, objectMapper);

        conversationService = Mockito.mock(ConversationService.class);
        modeRegistry = Mockito.mock(AgentModeRegistry.class);
        webAppHandler = Mockito.mock(AgentModeHandler.class);
        modelFactory = Mockito.mock(ModelFactory.class);
        turnEventService = Mockito.mock(TurnEventService.class);
        persistenceManager = Mockito.mock(TurnPersistenceManager.class);
        agentStateManager = Mockito.mock(AgentStateManager.class);
        turnExecutor = Mockito.mock(ExecutorService.class);

        when(modeRegistry.requireHandler(AgentModeEnum.WEB_APP)).thenReturn(webAppHandler);
        when(webAppHandler.primaryModelSlot()).thenReturn(ModelSlotEnum.CHAT);
        when(modelFactory.hasSlot(ModelSlotEnum.CHAT)).thenReturn(true);
        when(modelFactory.getModelName(ModelSlotEnum.CHAT)).thenReturn("qwen-plus");
        doAnswer(inv -> {
            Runnable task = inv.getArgument(0);
            task.run();
            return null;
        }).when(turnExecutor).submit(any(Runnable.class));

        turnService = new TurnServiceImpl(
                new WebAgentProperties(),
                conversationService,
                siteService,
                modeRegistry,
                modelFactory,
                turnEventService,
                persistenceManager,
                agentStateManager,
                selectionContextManager,
                objectMapper,
                turnExecutor);
    }

    @SuppressWarnings("unchecked")
    @Test
    void submitTurnPersistsSelectionBlockAndEditLastTurnInheritsSelectionsLosslessly() {
        ConversationDTO conv = new ConversationDTO();
        conv.setId(20L);
        conv.setUserId(1L);
        conv.setMode("web_app");
        conv.setSessionId("chat-20");
        conv.setTitle("咖啡馆网站");
        when(conversationService.requireOwnedConversation(1L, 20L)).thenReturn(conv);

        SiteDTO site = new SiteDTO();
        site.setId(15L);
        when(siteService.findByConversationId(20L)).thenReturn(site);

        ChatTurnPO turn1 = new ChatTurnPO();
        turn1.setId(101L);
        turn1.setConversationId(20L);
        turn1.setUserId(1L);
        when(persistenceManager.insertRunningTurn(eq(20L), eq(1L), eq(AgentModeEnum.WEB_APP), any(), any(), any()))
                .thenReturn(turn1);
        when(turnEventService.publish(eq(101L), eq(SseEventTypeEnum.TURN_START), any())).thenReturn(1);
        when(turnEventService.publish(eq(101L), eq(SseEventTypeEnum.TURN_END), any())).thenReturn(2);

        VisualSelectionDTO sel = new VisualSelectionDTO();
        sel.setKind(VisualSelectionDTO.KIND_WEB_ELEMENT);
        sel.setSiteId(15L);
        sel.setVersion(2);
        sel.setFilePath("src/components/PricingCard.vue");
        sel.setLine(12);
        sel.setColumn(5);
        sel.setOwnerFilePath("src/views/HomeView.vue");
        sel.setOwnerLine(44);
        sel.setTagName("button");
        sel.setSelector("button.buy-btn");
        sel.setTextSnippet("立即开通");
        sel.setHtmlSnippet("<button class=\"buy-btn\">立即开通</button>");

        SubmitTurnRequest submitReq = new SubmitTurnRequest();
        submitReq.setConversationId(20L);
        submitReq.setContent("把这个按钮改成渐变翡翠绿");
        submitReq.setSelections(List.of(sel));

        turnService.submitTurn(1L, submitReq);

        ArgumentCaptor<Map<String, Object>> blockCaptor = ArgumentCaptor.forClass(Map.class);
        verify(persistenceManager).saveUserMessageAndTouchConversation(
                eq(conv), eq(101L), eq("把这个按钮改成渐变翡翠绿"), blockCaptor.capture(), any());
        Map<String, Object> savedSelectionBlock = blockCaptor.getValue();
        assertThat(savedSelectionBlock).containsEntry("type", MessageBlockTypeEnum.SELECTION.getCode());

        ArgumentCaptor<TurnExecutionContext> execCaptor = ArgumentCaptor.forClass(TurnExecutionContext.class);
        verify(webAppHandler).execute(execCaptor.capture(), any());
        assertThat(execCaptor.getValue().selections()).hasSize(1);
        assertThat(execCaptor.getValue().selections().get(0).getFilePath()).isEqualTo("src/components/PricingCard.vue");

        // 模拟 editLastTurn：上一条用户消息的 blocks 中包含刚才落盘的 selection 块
        ChatMessagePO lastUserMsg = new ChatMessagePO();
        lastUserMsg.setId(500L);
        lastUserMsg.setTurnId(101L);
        lastUserMsg.setRole("user");
        lastUserMsg.setBlocks(List.of(savedSelectionBlock, Map.of("type", "text", "text", "把这个按钮改成渐变翡翠绿")));
        when(persistenceManager.hasActiveTurn(20L)).thenReturn(false);
        when(persistenceManager.findLastUserMessage(20L)).thenReturn(lastUserMsg);
        when(persistenceManager.listMessagesBefore(20L, 500L)).thenReturn(List.of());

        EditLastTurnRequest editReq = new EditLastTurnRequest();
        editReq.setConversationId(20L);
        editReq.setMessageId(500L);
        editReq.setContent("把这个按钮改成琥珀金并加大圆角");

        turnService.editLastTurn(1L, editReq);

        ArgumentCaptor<Map<String, Object>> editedBlockCaptor = ArgumentCaptor.forClass(Map.class);
        verify(persistenceManager).saveUserMessageAndTouchConversation(
                eq(conv), eq(101L), eq("把这个按钮改成琥珀金并加大圆角"), editedBlockCaptor.capture(), any());
        assertThat(editedBlockCaptor.getValue()).containsEntry("type", MessageBlockTypeEnum.SELECTION.getCode());

        ArgumentCaptor<TurnExecutionContext> editedExecCaptor = ArgumentCaptor.forClass(TurnExecutionContext.class);
        verify(webAppHandler, Mockito.times(2)).execute(editedExecCaptor.capture(), any());
        TurnExecutionContext secondExec = editedExecCaptor.getAllValues().get(1);
        assertThat(secondExec.selections()).hasSize(1);
        assertThat(secondExec.selections().get(0).getOwnerFilePath()).isEqualTo("src/views/HomeView.vue");
        assertThat(secondExec.selections().get(0).getOwnerLine()).isEqualTo(44);
    }

    @Test
    void webAppBuilderAndPptModeHandlersInjectDualLayerAndPptBlockContexts() {
        when(siteCodeService.readFile(argThat((SiteFileQueryParam p) ->
                p != null && "src/components/PricingCard.vue".equals(p.getPath()))))
                .thenReturn(new SiteFileContentVO("src/components/PricingCard.vue", "<button>Buy</button>"));

        VisualSelectionDTO webSel = new VisualSelectionDTO();
        webSel.setKind(VisualSelectionDTO.KIND_WEB_ELEMENT);
        webSel.setSiteId(15L);
        webSel.setVersion(2);
        webSel.setFilePath("src/components/PricingCard.vue");
        webSel.setLine(1);
        webSel.setTextSnippet("Buy");

        String webCtx = selectionContextManager.buildWebElementsContext(1L, 15L, List.of(webSel));
        WebAppModeHandler realWebHandler = new WebAppModeHandler(
                new WebAgentProperties(),
                modelFactory,
                (DistributedStore) null,
                (SharedUserMemoryStore) null,
                Mockito.mock(BuildAndPreviewSiteTool.class),
                selectionContextManager);
        TurnExecutionContext webTurnCtx = new TurnExecutionContext(
                1L, 20L, 101L, "chat-20", AgentModeEnum.WEB_APP, 15L,
                "把按钮文字改成立即购买", List.of(), List.of(webSel), null, new AtomicBoolean(false));
        String webEffective = realWebHandler.buildEffectiveUserPrompt(webTurnCtx, webCtx);
        assertThat(webEffective)
                .contains("<selected_elements>")
                .contains("src/components/PricingCard.vue:1")
                .endsWith("把按钮文字改成立即购买");

        String builderPrompt = WebBuilderServiceImpl.buildBuilderTaskPrompt("将按钮文案改为立即购买", webCtx);
        assertThat(builderPrompt)
                .contains("将按钮文案改为立即购买")
                .contains("<selected_elements>")
                .contains("src/components/PricingCard.vue");
        assertThat(WebBuilderServiceImpl.builderSystemPrompt())
                .contains("ownerFilePath")
                .contains("v-for")
                .contains("textSnippet")
                .contains("waSourceTaggerPlugin()");

        // PPT 块级注入验证
        PptBlockDTO block = new PptBlockDTO();
        block.setId("chart_1");
        block.setType("chart");
        block.setChartTitle("季度营收");
        PptSlideDTO slide = new PptSlideDTO();
        slide.setPageIndex(3);
        slide.setTitle("财务表现");
        slide.setBlocks(List.of(block));
        PptDeckVO deck = new PptDeckVO();
        deck.setId(88L);
        deck.setSlides(List.of(slide));
        when(pptService.buildAgentDeckSummary(1L, 30L)).thenReturn("deckId=88, status=READY");
        when(pptService.getByConversation(1L, 30L)).thenReturn(deck);

        VisualSelectionDTO pptSel = new VisualSelectionDTO();
        pptSel.setKind(VisualSelectionDTO.KIND_PPT_BLOCK);
        pptSel.setDeckId(88L);
        pptSel.setPageIndex(3);
        pptSel.setBlockId("chart_1");
        pptSel.setBlockType("chart");
        pptSel.setTextSnippet("季度营收");

        PptModeHandler realPptHandler = new PptModeHandler(
                new WebAgentProperties(),
                modelFactory,
                (DistributedStore) null,
                (SharedUserMemoryStore) null,
                new PptAgentToolFactory(pptService, objectMapper),
                pptService,
                selectionContextManager);
        TurnExecutionContext pptTurnCtx = new TurnExecutionContext(
                1L, 30L, 201L, "chat-30", AgentModeEnum.PPT, null,
                "把这个图表改成折线图", List.of(), List.of(pptSel), null, new AtomicBoolean(false));
        String pptEffective = realPptHandler.buildEffectiveUserPrompt(pptTurnCtx);
        assertThat(pptEffective)
                .contains("<current_ppt_deck_state>")
                .contains("<selected_ppt_blocks>")
                .contains("pageIndex=3 blockId=chart_1 blockType=chart")
                .contains("财务表现")
                .contains("季度营收")
                .endsWith("把这个图表改成折线图");
    }
}
