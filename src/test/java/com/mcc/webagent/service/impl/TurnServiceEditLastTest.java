package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.agent.mode.AgentModeHandler;
import com.mcc.webagent.agent.mode.AgentModeRegistry;
import com.mcc.webagent.agent.mode.HarnessAgentExecutor;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.AgentStateManager;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.request.EditLastTurnRequest;
import com.mcc.webagent.model.vo.SubmitTurnVO;
import com.mcc.webagent.service.ConversationService;
import com.mcc.webagent.service.SiteService;
import com.mcc.webagent.service.TurnEventService;
import com.mcc.webagent.service.VisualSelectionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;
import java.util.concurrent.ExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TurnServiceImpl#editLastTurn} 状态回滚、缓存驱逐与并发冲突校验单元测试。
 *
 * @author web-agent
 * @since 2026-11-28
 */
class TurnServiceEditLastTest {

    private ConversationService conversationService;
    private AgentModeRegistry modeRegistry;
    private AgentModeHandler chatHandler;
    private HarnessAgentExecutor harnessAgentExecutor;
    private ModelFactory modelFactory;
    private TurnEventService turnEventService;
    private TurnPersistenceManager persistenceManager;
    private AgentStateManager agentStateManager;
    private ExecutorService turnExecutor;
    private TurnServiceImpl turnService;

    @BeforeEach
    void setUp() {
        WebAgentProperties props = new WebAgentProperties();
        conversationService = Mockito.mock(ConversationService.class);
        SiteService siteService = Mockito.mock(SiteService.class);
        modeRegistry = Mockito.mock(AgentModeRegistry.class);
        chatHandler = Mockito.mock(AgentModeHandler.class);
        harnessAgentExecutor = Mockito.mock(HarnessAgentExecutor.class);
        modelFactory = Mockito.mock(ModelFactory.class);
        turnEventService = Mockito.mock(TurnEventService.class);
        persistenceManager = Mockito.mock(TurnPersistenceManager.class);
        agentStateManager = Mockito.mock(AgentStateManager.class);
        turnExecutor = Mockito.mock(ExecutorService.class);

        when(chatHandler.mode()).thenReturn(AgentModeEnum.CHAT);
        when(modeRegistry.requireHandler(AgentModeEnum.CHAT)).thenReturn(chatHandler);
        when(modelFactory.resolveOptional(any()))
                .thenReturn(java.util.Optional.of(new ModelFactory.ResolvedModel(ModelSlotEnum.CHAT, "chat", "qwen-plus", null)));

        turnService = new TurnServiceImpl(
                props,
                conversationService,
                siteService,
                modeRegistry,
                harnessAgentExecutor,
                modelFactory,
                turnEventService,
                persistenceManager,
                agentStateManager,
                Mockito.mock(VisualSelectionService.class),
                null,
                null,
                null,
                null,
                turnExecutor);
    }

    @Test
    void editLastTurnRewindsStateEvictsCacheDeletesMessagesAndLaunchesNewTurn() {
        ConversationDTO conv = sampleConv(10L, 1L);
        when(conversationService.findOwnedConversation(1L, 10L)).thenReturn(conv);
        when(persistenceManager.hasActiveTurn(10L)).thenReturn(false);

        ChatMessagePO lastUserMsg = new ChatMessagePO();
        lastUserMsg.setId(50L);
        lastUserMsg.setTurnId(5L);
        lastUserMsg.setRole("user");
        when(persistenceManager.findLastUserMessage(10L)).thenReturn(lastUserMsg);

        ChatTurnPO prevTurn = new ChatTurnPO();
        prevTurn.setId(5L);
        prevTurn.setBeforeContextSize(4);
        when(persistenceManager.findTurnById(5L)).thenReturn(prevTurn);

        List<ChatMessagePO> remaining = List.of(new ChatMessagePO());
        when(persistenceManager.listMessagesBefore(10L, 50L)).thenReturn(remaining);
        when(agentStateManager.getContextSize("1", "chat-10")).thenReturn(4);

        ChatTurnPO newTurn = new ChatTurnPO();
        newTurn.setId(6L);
        newTurn.setConversationId(10L);
        newTurn.setUserId(1L);
        when(persistenceManager.insertRunningTurn(eq(10L), eq(1L), eq(AgentModeEnum.CHAT), eq("qwen-plus"), eq(4)))
                .thenReturn(newTurn);
        when(turnEventService.publish(eq(6L), eq(SseEventTypeEnum.TURN_START), any())).thenReturn(1);

        EditLastTurnRequest req = new EditLastTurnRequest();
        req.setConversationId(10L);
        req.setMessageId(50L);
        req.setContent("修改后的新提问");

        SubmitTurnVO vo = turnService.editLastTurn(1L, req);

        assertThat(vo.getTurnId()).isEqualTo(6L);
        assertThat(vo.getStatus()).isEqualTo("RUNNING");
        verify(persistenceManager).markTurnsRewoundFrom(10L, 5L);
        verify(agentStateManager).rewindStateBeforeLastTurn("1", "chat-10", 4, remaining);
        verify(harnessAgentExecutor).evictStateCache(AgentModeEnum.CHAT, "1", "chat-10");
        verify(persistenceManager).rewindMessagesFrom(conv, 50L);
        verify(persistenceManager).insertUserMessage(eq(conv), eq(6L), eq("修改后的新提问"));
        verify(turnExecutor).submit(any(Runnable.class));
    }

    @Test
    void editLastTurnRejectsNonLastUserMessage() {
        ConversationDTO conv = sampleConv(10L, 1L);
        when(conversationService.findOwnedConversation(1L, 10L)).thenReturn(conv);
        when(persistenceManager.hasActiveTurn(10L)).thenReturn(false);

        ChatMessagePO lastUserMsg = new ChatMessagePO();
        lastUserMsg.setId(50L);
        when(persistenceManager.findLastUserMessage(10L)).thenReturn(lastUserMsg);

        EditLastTurnRequest req = new EditLastTurnRequest();
        req.setConversationId(10L);
        req.setMessageId(48L);
        req.setContent("尝试修改更早的提问");

        assertThatThrownBy(() -> turnService.editLastTurn(1L, req))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("仅支持编辑最后一条用户提问");
        verify(agentStateManager, never()).rewindStateBeforeLastTurn(anyString(), any(), any(), any());
        verify(harnessAgentExecutor, never()).evictStateCache(any(), anyString(), any());
    }

    @Test
    void editLastTurnRejectsWhenActiveTurnRunningWith409Conflict() {
        ConversationDTO conv = sampleConv(10L, 1L);
        when(conversationService.findOwnedConversation(1L, 10L)).thenReturn(conv);
        when(persistenceManager.hasActiveTurn(10L)).thenReturn(true);

        EditLastTurnRequest req = new EditLastTurnRequest();
        req.setConversationId(10L);
        req.setContent("并发编辑");

        assertThatThrownBy(() -> turnService.editLastTurn(1L, req))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.TURN_ACTIVE_CONFLICT);
        verify(persistenceManager, never()).rewindMessagesFrom(any(), any());
        verify(agentStateManager, never()).rewindStateBeforeLastTurn(anyString(), any(), any(), any());
    }

    @Test
    void editLastTurnOnGroupConversationPreservesGroupAgentUserKeyAndMemoryIsolation() {
        ConversationDTO groupConv = sampleConv(20L, 900L);
        groupConv.setSourceChannel(ChannelTypeEnum.QQ_BOT.getCode());
        groupConv.setSourceScope(ChannelChatScopeEnum.GROUP.getCode());
        groupConv.setAgentUserKey("group:qq_bot:grp-88");
        when(conversationService.findOwnedConversation(900L, 20L)).thenReturn(groupConv);
        when(persistenceManager.hasActiveTurn(20L)).thenReturn(false);

        ChatMessagePO lastUserMsg = new ChatMessagePO();
        lastUserMsg.setId(60L);
        lastUserMsg.setTurnId(8L);
        lastUserMsg.setRole("user");
        when(persistenceManager.findLastUserMessage(20L)).thenReturn(lastUserMsg);

        ChatTurnPO prevTurn = new ChatTurnPO();
        prevTurn.setId(8L);
        prevTurn.setBeforeContextSize(2);
        when(persistenceManager.findTurnById(8L)).thenReturn(prevTurn);
        when(persistenceManager.listMessagesBefore(20L, 60L)).thenReturn(List.of());
        when(agentStateManager.getContextSize("group:qq_bot:grp-88", "chat-20")).thenReturn(2);

        ChatTurnPO newTurn = new ChatTurnPO();
        newTurn.setId(9L);
        newTurn.setConversationId(20L);
        newTurn.setUserId(900L);
        when(persistenceManager.insertRunningTurn(eq(20L), eq(900L), eq(AgentModeEnum.CHAT), eq("qwen-plus"), eq(2)))
                .thenReturn(newTurn);
        when(turnEventService.publish(eq(9L), eq(SseEventTypeEnum.TURN_START), any())).thenReturn(1);
        when(turnEventService.publish(eq(9L), eq(SseEventTypeEnum.TURN_END), any())).thenReturn(2);
        doAnswer(inv -> {
            Runnable task = inv.getArgument(0);
            task.run();
            return null;
        }).when(turnExecutor).submit(any(Runnable.class));

        EditLastTurnRequest req = new EditLastTurnRequest();
        req.setConversationId(20L);
        req.setMessageId(60L);
        req.setContent("群聊重答测试");

        turnService.editLastTurn(900L, req);

        verify(agentStateManager).rewindStateBeforeLastTurn("group:qq_bot:grp-88", "chat-20", 2, List.of());
        verify(harnessAgentExecutor).evictStateCache(AgentModeEnum.CHAT, "group:qq_bot:grp-88", "chat-20");

        ArgumentCaptor<TurnExecutionContext> ctxCaptor = ArgumentCaptor.forClass(TurnExecutionContext.class);
        verify(chatHandler).execute(ctxCaptor.capture(), any());
        assertThat(ctxCaptor.getValue().resolveAgentUserKey()).isEqualTo("group:qq_bot:grp-88");
        assertThat(ctxCaptor.getValue().disableLongTermMemory()).isTrue();
        assertThat(ctxCaptor.getValue().sourceChannel()).isEqualTo(ChannelTypeEnum.QQ_BOT);
        assertThat(ctxCaptor.getValue().sourceScope()).isEqualTo(ChannelChatScopeEnum.GROUP);
    }

    private static ConversationDTO sampleConv(Long id, Long userId) {
        ConversationDTO dto = new ConversationDTO();
        dto.setId(id);
        dto.setUserId(userId);
        dto.setMode("chat");
        dto.setSessionId("chat-" + id);
        dto.setTitle("测试会话");
        dto.setMessageCount(4);
        return dto;
    }
}
