package com.mcc.webagent.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.mapper.ChatConversationMapper;
import com.mcc.webagent.mapper.ChatMessageMapper;
import com.mcc.webagent.mapper.ChatTurnMapper;
import com.mcc.webagent.model.po.ChatConversationPO;
import com.mcc.webagent.model.po.ChatTurnPO;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ConversationServiceImpl} 会话删除与鉴权单元测试。
 *
 * @author mcc
 * @since 2026-11-25
 */
class ConversationServiceImplTest {

    private ChatConversationMapper conversationMapper;
    private ChatMessageMapper messageMapper;
    private ChatTurnMapper turnMapper;
    private ConversationServiceImpl service;

    @BeforeAll
    static void initMybatisPlusLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, ChatConversationPO.class);
        TableInfoHelper.initTableInfo(assistant, ChatTurnPO.class);
    }

    @BeforeEach
    void setUp() {
        conversationMapper = Mockito.mock(ChatConversationMapper.class);
        messageMapper = Mockito.mock(ChatMessageMapper.class);
        turnMapper = Mockito.mock(ChatTurnMapper.class);
        service = new ConversationServiceImpl(
                conversationMapper,
                messageMapper,
                turnMapper,
                null,
                null,
                null,
                null,
                null);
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
        conv.setTitle("测试会话");
        return conv;
    }
}
