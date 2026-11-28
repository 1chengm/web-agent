package com.mcc.webagent.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.manager.AgentStateManager;
import com.mcc.webagent.mapper.ChatConversationMapper;
import com.mcc.webagent.mapper.ChatMessageMapper;
import com.mcc.webagent.mapper.ChatTurnMapper;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.po.ChatConversationPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.request.ForkConversationRequest;
import com.mcc.webagent.model.vo.ConversationVO;
import com.mcc.webagent.service.SiteService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ConversationServiceImpl} 无损会话分叉（Fork）、会话删除与鉴权单元测试。
 *
 * @author mcc
 * @since 2026-11-25
 */
class ConversationServiceImplTest {

    private ChatConversationMapper conversationMapper;
    private ChatMessageMapper messageMapper;
    private ChatTurnMapper turnMapper;
    private SiteService siteService;
    private AgentStateManager agentStateManager;
    private ConversationServiceImpl service;

    @BeforeAll
    static void initMybatisPlusLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, ChatConversationPO.class);
        TableInfoHelper.initTableInfo(assistant, ChatMessagePO.class);
        TableInfoHelper.initTableInfo(assistant, ChatTurnPO.class);
    }

    @BeforeEach
    void setUp() {
        conversationMapper = Mockito.mock(ChatConversationMapper.class);
        messageMapper = Mockito.mock(ChatMessageMapper.class);
        turnMapper = Mockito.mock(ChatTurnMapper.class);
        siteService = Mockito.mock(SiteService.class);
        agentStateManager = Mockito.mock(AgentStateManager.class);
        service = new ConversationServiceImpl(
                conversationMapper,
                messageMapper,
                turnMapper,
                null,
                null,
                siteService,
                null,
                agentStateManager);
    }

    @Test
    void forkConversationClonesMessagesLosslesslyWithSameModeDefault() {
        ChatConversationPO source = buildConversation(10L, 1L, false);
        source.setMode("chat");
        source.setSessionId("chat-10");
        source.setTitle("架构讨论");
        when(conversationMapper.selectById(10L)).thenReturn(source);

        ChatMessagePO m1 = buildMessage(101L, 10L, 1L, "user", "你好");
        ChatMessagePO m2 = buildMessage(102L, 10L, 1L, "assistant", "你好，请问有什么可以帮您？");
        when(messageMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(m1, m2));

        ChatTurnPO turn1 = new ChatTurnPO();
        turn1.setId(1L);
        turn1.setAfterContextSize(2);
        when(turnMapper.selectById(1L)).thenReturn(turn1);

        doAnswer(inv -> {
            ChatConversationPO inserted = inv.getArgument(0);
            inserted.setId(99L);
            return 1;
        }).when(conversationMapper).insert(any(ChatConversationPO.class));

        ConversationVO vo = service.forkConversation(1L, 10L, null);

        assertThat(vo.getId()).isEqualTo(99L);
        assertThat(vo.getMode()).isEqualTo("chat");
        assertThat(vo.getParentConversationId()).isEqualTo(10L);
        assertThat(vo.getForkFromMessageId()).isEqualTo(102L);
        assertThat(vo.getMessageCount()).isEqualTo(2);
        assertThat(vo.getTitle()).isEqualTo("架构讨论 （分支）");

        ArgumentCaptor<ChatMessagePO> msgCaptor = ArgumentCaptor.forClass(ChatMessagePO.class);
        verify(messageMapper, times(2)).insert(msgCaptor.capture());
        List<ChatMessagePO> cloned = msgCaptor.getAllValues();
        assertThat(cloned).allSatisfy(msg -> {
            assertThat(msg.getConversationId()).isEqualTo(99L);
            assertThat(msg.getTurnId()).isNull();
            assertThat(msg.getInherited()).isTrue();
        });
        assertThat(cloned.get(0).getTextPreview()).isEqualTo("你好");
        assertThat(cloned.get(1).getTextPreview()).isEqualTo("你好，请问有什么可以帮您？");

        verify(agentStateManager).cloneStateForFork(
                eq(1L),
                eq("chat-10"),
                eq("chat-99"),
                eq(2),
                eq(false),
                eq(List.of(m1, m2)));
        verify(siteService, never()).createForConversation(any(), any(), any());
    }

    @Test
    void forkConversationSlicesAtAnchorMessageAndSupportsCrossModeWebApp() {
        ChatConversationPO source = buildConversation(10L, 1L, false);
        source.setMode("chat");
        source.setSessionId("chat-10");
        source.setTitle("咖啡馆需求");
        when(conversationMapper.selectById(10L)).thenReturn(source);

        ChatMessagePO m1 = buildMessage(201L, 10L, 11L, "user", "第一轮提问");
        ChatMessagePO m2 = buildMessage(202L, 10L, 11L, "assistant", "第一轮回答");
        ChatMessagePO m3 = buildMessage(203L, 10L, 12L, "user", "第二轮提问");
        when(messageMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(m1, m2, m3));

        ChatTurnPO turn11 = new ChatTurnPO();
        turn11.setId(11L);
        turn11.setAfterContextSize(2);
        when(turnMapper.selectById(11L)).thenReturn(turn11);

        doAnswer(inv -> {
            ChatConversationPO inserted = inv.getArgument(0);
            inserted.setId(88L);
            return 1;
        }).when(conversationMapper).insert(any(ChatConversationPO.class));

        SiteDTO createdSite = new SiteDTO();
        createdSite.setId(77L);
        when(siteService.createForConversation(eq(1L), eq(88L), any())).thenReturn(createdSite);

        ForkConversationRequest req = new ForkConversationRequest();
        req.setTargetMode("web_app");
        req.setForkFromMessageId(202L);

        ConversationVO vo = service.forkConversation(1L, 10L, req);

        assertThat(vo.getId()).isEqualTo(88L);
        assertThat(vo.getMode()).isEqualTo("web_app");
        assertThat(vo.getSiteId()).isEqualTo(77L);
        assertThat(vo.getForkFromMessageId()).isEqualTo(202L);
        assertThat(vo.getMessageCount()).isEqualTo(2);
        assertThat(vo.getTitle()).contains("（应用）");

        verify(messageMapper, times(2)).insert(any(ChatMessagePO.class));
        verify(agentStateManager).cloneStateForFork(
                eq(1L),
                eq("chat-10"),
                eq("chat-88"),
                eq(2),
                eq(true),
                eq(List.of(m1, m2)));
    }

    @Test
    void forkConversationRejectsUnknownAnchorMessageId() {
        ChatConversationPO source = buildConversation(10L, 1L, false);
        source.setMode("chat");
        when(conversationMapper.selectById(10L)).thenReturn(source);
        when(messageMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(buildMessage(201L, 10L, 11L, "user", "hi")));

        ForkConversationRequest req = new ForkConversationRequest();
        req.setForkFromMessageId(999L);

        assertThatThrownBy(() -> service.forkConversation(1L, 10L, req))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("分叉消息不存在");
        verify(conversationMapper, never()).insert(any(ChatConversationPO.class));
    }

    @Test
    void deleteConversationSoftDeletesOwnedIdleConversation() {
        ChatConversationPO conv = buildConversation(10L, 1L, false);
        when(conversationMapper.selectById(10L)).thenReturn(conv);
        when(turnMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
        when(conversationMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);

        service.deleteConversation(1L, 10L);

        verify(conversationMapper).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void deleteConversationRejectsWhenActiveTurnRunning() {
        ChatConversationPO conv = buildConversation(10L, 1L, false);
        when(conversationMapper.selectById(10L)).thenReturn(conv);
        when(turnMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(1L);

        assertThatThrownBy(() -> service.deleteConversation(1L, 10L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.TURN_ACTIVE_CONFLICT);

        verify(conversationMapper, never()).update(any(), any());
    }

    @Test
    void deleteConversationRejectsOtherUsersConversation() {
        ChatConversationPO conv = buildConversation(10L, 2L, false);
        when(conversationMapper.selectById(10L)).thenReturn(conv);

        assertThatThrownBy(() -> service.deleteConversation(1L, 10L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FORBIDDEN);

        verify(conversationMapper, never()).update(any(), any());
    }

    @Test
    void deleteConversationRejectsAlreadyDeletedConversation() {
        ChatConversationPO conv = buildConversation(10L, 1L, true);
        when(conversationMapper.selectById(10L)).thenReturn(conv);

        assertThatThrownBy(() -> service.deleteConversation(1L, 10L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.NOT_FOUND);

        verify(conversationMapper, never()).update(any(), any());
    }

    private static ChatConversationPO buildConversation(Long id, Long userId, boolean deleted) {
        ChatConversationPO conv = new ChatConversationPO();
        conv.setId(id);
        conv.setUserId(userId);
        conv.setDeleted(deleted);
        conv.setMode("chat");
        conv.setTitle("测试会话");
        return conv;
    }

    private static ChatMessagePO buildMessage(
            Long id, Long conversationId, Long turnId, String role, String text) {
        ChatMessagePO msg = new ChatMessagePO();
        msg.setId(id);
        msg.setConversationId(conversationId);
        msg.setTurnId(turnId);
        msg.setRole(role);
        msg.setBlocks(List.of(Map.of("type", "text", "text", text)));
        msg.setTextPreview(text);
        msg.setCreatedAt(OffsetDateTime.now());
        return msg;
    }
}
