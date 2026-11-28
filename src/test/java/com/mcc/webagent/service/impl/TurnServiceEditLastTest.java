package com.mcc.webagent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.config.ModelFactory;
import com.mcc.webagent.agent.mode.AgentModeHandler;
import com.mcc.webagent.agent.mode.AgentModeRegistry;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.SseEventTypeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.AgentStateManager;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.manager.VisualSelectionContextManager;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.request.EditLastTurnRequest;
import com.mcc.webagent.model.vo.SubmitTurnVO;
import com.mcc.webagent.service.ConversationService;
import com.mcc.webagent.service.SiteService;
import com.mcc.webagent.service.TurnEventService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.concurrent.ExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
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
        modelFactory = Mockito.mock(ModelFactory.class);
        turnEventService = Mockito.mock(TurnEventService.class);
        persistenceManager = Mockito.mock(TurnPersistenceManager.class);
        agentStateManager = Mockito.mock(AgentStateManager.class);
        turnExecutor = Mockito.mock(ExecutorService.class);

        when(modeRegistry.requireHandler(AgentModeEnum.CHAT)).thenReturn(chatHandler);
        when(modelFactory.hasSlot(ModelSlotEnum.CHAT)).thenReturn(true);
        when(modelFactory.getModelName(ModelSlotEnum.CHAT)).thenReturn("qwen-plus");

        turnService = new TurnServiceImpl(
                props,
                conversationService,
                siteService,
                modeRegistry,
                modelFactory,
                turnEventService,
                persistenceManager,
                agentStateManager,
                Mockito.mock(VisualSelectionContextManager.class),
                new ObjectMapper(),
                turnExecutor);
    }

    @Test
    void editLastTurnRewindsStateEvictsCacheDeletesMessagesAndLaunchesNewTurn() {
        ConversationDTO conv = sampleConv(10L, 1L);
        when(conversationService.requireOwnedConversation(1L, 10L)).thenReturn(conv);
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
        when(agentStateManager.getContextSize(1L, "chat-10")).thenReturn(4);

        ChatTurnPO newTurn = new ChatTurnPO();
        newTurn.setId(6L);
        newTurn.setConversationId(10L);
        newTurn.setUserId(1L);
        when(persistenceManager.insertRunningTurn(eq(10L), eq(1L), eq(AgentModeEnum.CHAT), eq("qwen-plus"), eq(4), any()))
                .thenReturn(newTurn);
        when(turnEventService.publish(eq(6L), eq(SseEventTypeEnum.TURN_START), any())).thenReturn(1);

        EditLastTurnRequest req = new EditLastTurnRequest();
        req.setConversationId(10L);
        req.setMessageId(50L);
        req.setContent("修改后的新提问");

        SubmitTurnVO vo = turnService.editLastTurn(1L, req);

        assertThat(vo.getTurnId()).isEqualTo(6L);
        assertThat(vo.getStatus()).isEqualTo("RUNNING");
        verify(agentStateManager).rewindStateBeforeLastTurn(1L, "chat-10", 4, remaining);
        verify(chatHandler).evictStateCache(1L, "chat-10");
        verify(persistenceManager).rewindMessagesFrom(conv, 50L);
        verify(persistenceManager).saveUserMessageAndTouchConversation(eq(conv), eq(6L), eq("修改后的新提问"), any());
        verify(turnExecutor).submit(any(Runnable.class));
    }

    @Test
    void editLastTurnRejectsNonLastUserMessage() {
        ConversationDTO conv = sampleConv(10L, 1L);
        when(conversationService.requireOwnedConversation(1L, 10L)).thenReturn(conv);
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
        verify(agentStateManager, never()).rewindStateBeforeLastTurn(any(), any(), any(), any());
        verify(chatHandler, never()).evictStateCache(any(), any());
    }

    @Test
    void editLastTurnRejectsWhenActiveTurnRunningWith409Conflict() {
        ConversationDTO conv = sampleConv(10L, 1L);
        when(conversationService.requireOwnedConversation(1L, 10L)).thenReturn(conv);
        when(persistenceManager.hasActiveTurn(10L)).thenReturn(true);

        EditLastTurnRequest req = new EditLastTurnRequest();
        req.setConversationId(10L);
        req.setContent("并发编辑");

        assertThatThrownBy(() -> turnService.editLastTurn(1L, req))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.TURN_ACTIVE_CONFLICT);
        verify(persistenceManager, never()).rewindMessagesFrom(any(), any());
        verify(agentStateManager, never()).rewindStateBeforeLastTurn(any(), any(), any(), any());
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
