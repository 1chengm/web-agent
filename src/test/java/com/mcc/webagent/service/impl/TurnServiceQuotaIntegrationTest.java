package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.mode.AgentModeHandler;
import com.mcc.webagent.agent.mode.AgentModeRegistry;
import com.mcc.webagent.agent.mode.HarnessAgentExecutor;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.ModelProtocolEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.AgentStateManager;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.dto.QuotaFreezeResultDTO;
import com.mcc.webagent.model.dto.QuotaOperationDTO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.request.SubmitTurnRequest;
import com.mcc.webagent.service.ConversationService;
import com.mcc.webagent.service.SiteService;
import com.mcc.webagent.service.TurnEventService;
import com.mcc.webagent.service.UserModelProviderService;
import com.mcc.webagent.service.UserQuotaService;
import com.mcc.webagent.service.VisualSelectionService;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.model.ChatUsage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TurnServiceImpl} 平台配额预冻结/结算/释放、BYOK 跳过冻结、步级止损与启动孤儿自愈集成单元测试。
 */
class TurnServiceQuotaIntegrationTest {

    private ConversationService conversationService;
    private AgentModeHandler chatHandler;
    private TurnEventService turnEventService;
    private TurnPersistenceManager persistenceManager;
    private UserQuotaService quotaService;
    private UserModelProviderService providerService;
    private ExecutorService turnExecutor;
    private TurnServiceImpl turnService;

    @BeforeEach
    void setUp() {
        WebAgentProperties props = new WebAgentProperties();
        conversationService = Mockito.mock(ConversationService.class);
        AgentModeRegistry modeRegistry = Mockito.mock(AgentModeRegistry.class);
        chatHandler = Mockito.mock(AgentModeHandler.class);
        turnEventService = Mockito.mock(TurnEventService.class);
        persistenceManager = Mockito.mock(TurnPersistenceManager.class);
        quotaService = Mockito.mock(UserQuotaService.class);
        providerService = Mockito.mock(UserModelProviderService.class);
        turnExecutor = Mockito.mock(ExecutorService.class);

        when(chatHandler.mode()).thenReturn(AgentModeEnum.CHAT);
        when(chatHandler.primaryModelSlot()).thenReturn(ModelSlotEnum.CHAT);
        when(modeRegistry.requireHandler(AgentModeEnum.CHAT)).thenReturn(chatHandler);
        when(turnEventService.publish(any(), any(), any())).thenReturn(1);

        doAnswer(inv -> {
            ((Runnable) inv.getArgument(0)).run();
            return null;
        }).when(turnExecutor).submit(any(Runnable.class));

        turnService = new TurnServiceImpl(
                props,
                conversationService,
                Mockito.mock(SiteService.class),
                modeRegistry,
                Mockito.mock(HarnessAgentExecutor.class),
                Mockito.mock(ModelFactory.class),
                turnEventService,
                persistenceManager,
                Mockito.mock(AgentStateManager.class),
                Mockito.mock(VisualSelectionService.class),
                Mockito.mock(UserAccountManager.class),
                quotaService,
                providerService,
                null,
                turnExecutor);
    }

    @Test
    void platformModelFreezesAndSettlesWithCacheDiscountWhileByokBypassesQuota() {
        ConversationDTO conv = new ConversationDTO();
        conv.setId(10L);
        conv.setUserId(5L);
        conv.setMode("chat");
        conv.setSessionId("chat-10");
        when(conversationService.findOwnedConversation(5L, 10L)).thenReturn(conv);

        // 1) 平台模型：走冻结 + 0.2x 缓存折扣结算
        ModelFactory.ResolvedModel platformModel = new ModelFactory.ResolvedModel(
                ModelSlotEnum.CHAT, "chat", "qwen4-max", null);
        when(providerService.resolveForTurn(5L, ModelSlotEnum.CHAT, null, null))
                .thenReturn(Optional.of(platformModel));

        ChatTurnPO turn1 = new ChatTurnPO();
        turn1.setId(100L);
        turn1.setConversationId(10L);
        turn1.setUserId(5L);
        when(persistenceManager.insertRunningTurn(eq(10L), eq(5L), eq(AgentModeEnum.CHAT), eq("qwen4-max"), any()))
                .thenReturn(turn1);
        when(quotaService.freeze(any())).thenReturn(QuotaFreezeResultDTO.builder()
                .bypassed(false)
                .actualFrozen(50_000L)
                .availableAfter(4_950_000L)
                .bizNo("FREEZE:TURN:100")
                .build());

        doAnswer(inv -> {
            com.mcc.webagent.agent.context.TurnExecutionContext ctx = inv.getArgument(0);
            ChatUsage usage = ChatUsage.builder()
                    .inputTokens(10_000)
                    .cachedTokens(5_000)
                    .outputTokens(1_000)
                    .build();
            ctx.eventMapper().getTelemetry().recordAuxiliaryCall(usage, 100L, 200L, 5);
            return null;
        }).when(chatHandler).execute(any(), any());

        SubmitTurnRequest req1 = new SubmitTurnRequest();
        req1.setConversationId(10L);
        req1.setContent("你好");
        turnService.submitTurn(5L, req1);

        ArgumentCaptor<QuotaOperationDTO> settleCaptor = ArgumentCaptor.forClass(QuotaOperationDTO.class);
        verify(quotaService).settle(settleCaptor.capture());
        // uncached=5000 + round(5000*0.2)=1000 + out=1000 => 7000
        assertThat(settleCaptor.getValue().getAmount()).isEqualTo(7_000L);
        assertThat(settleCaptor.getValue().getFreezeBizNo()).isEqualTo("FREEZE:TURN:100");

        // 2) 自定义 BYOK 模型：跳过冻结与结算
        Mockito.clearInvocations(quotaService);
        ModelFactory.ResolvedModel byokModel = new ModelFactory.ResolvedModel(
                ModelSlotEnum.CHAT, "custom:acme", "deepseek-chat", null,
                ModelFactory.DEFAULT_CONTEXT_WINDOW, ModelProtocolEnum.OPENAI_COMPAT, false, true, "provider:1:deepseek-chat");
        when(providerService.resolveForTurn(5L, ModelSlotEnum.CHAT, "provider:1:deepseek-chat", null))
                .thenReturn(Optional.of(byokModel));

        ChatTurnPO turn2 = new ChatTurnPO();
        turn2.setId(101L);
        turn2.setConversationId(10L);
        turn2.setUserId(5L);
        when(persistenceManager.insertRunningTurn(eq(10L), eq(5L), eq(AgentModeEnum.CHAT), eq("deepseek-chat"), any()))
                .thenReturn(turn2);

        SubmitTurnRequest req2 = new SubmitTurnRequest();
        req2.setConversationId(10L);
        req2.setContent("BYOK测试");
        req2.setModelRef("provider:1:deepseek-chat");
        turnService.submitTurn(5L, req2);

        verify(quotaService, never()).freeze(any());
        verify(quotaService, never()).settle(any());
        verify(quotaService, never()).release(any());
    }

    @Test
    void insufficientQuotaAbortsBeforeSubmittingExecutorAndStartupReconcilesOrphans() {
        ConversationDTO conv = new ConversationDTO();
        conv.setId(11L);
        conv.setUserId(6L);
        conv.setMode("chat");
        conv.setSessionId("chat-11");
        when(conversationService.findOwnedConversation(6L, 11L)).thenReturn(conv);
        when(providerService.resolveForTurn(6L, ModelSlotEnum.CHAT, null, null))
                .thenReturn(Optional.of(new ModelFactory.ResolvedModel(ModelSlotEnum.CHAT, "chat", "qwen4-max", null)));
        ChatTurnPO turn = new ChatTurnPO();
        turn.setId(200L);
        turn.setConversationId(11L);
        turn.setUserId(6L);
        when(persistenceManager.insertRunningTurn(any(), any(), any(), any(), any())).thenReturn(turn);
        when(quotaService.freeze(any())).thenThrow(BusinessException.of(ErrorCodeEnum.QUOTA_INSUFFICIENT));

        SubmitTurnRequest req = new SubmitTurnRequest();
        req.setConversationId(11L);
        req.setContent("配额不足测试");
        assertThatThrownBy(() -> turnService.submitTurn(6L, req))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.QUOTA_INSUFFICIENT);
        verify(turnExecutor, never()).submit(any(Runnable.class));

        // 进程重启孤儿自愈释放冻结
        ChatTurnPO orphan = new ChatTurnPO();
        orphan.setId(300L);
        orphan.setUserId(9L);
        when(persistenceManager.reconcileOrphanTurnsReturning()).thenReturn(List.of(orphan));

        turnService.reconcileOrphanTurnsOnStartup();

        ArgumentCaptor<QuotaOperationDTO> releaseCaptor = ArgumentCaptor.forClass(QuotaOperationDTO.class);
        verify(quotaService).release(releaseCaptor.capture());
        assertThat(releaseCaptor.getValue().getUserId()).isEqualTo(9L);
        assertThat(releaseCaptor.getValue().getFreezeBizNo()).isEqualTo("FREEZE:TURN:300");
    }
}
