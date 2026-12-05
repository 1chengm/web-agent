package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.mapper.ArtifactMapper;
import com.mcc.webagent.mapper.ChatConversationMapper;
import com.mcc.webagent.mapper.ChatMessageMapper;
import com.mcc.webagent.mapper.ChatTurnMapper;
import com.mcc.webagent.mapper.PptDeckMapper;
import com.mcc.webagent.mapper.ToolCallLogMapper;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.param.MessageDeltaQueryParam;
import com.mcc.webagent.model.po.ArtifactPO;
import com.mcc.webagent.model.po.ChatConversationPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.po.PptDeckPO;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TurnPersistenceManagerTest {

    private ChatConversationMapper convMapper;
    private ChatTurnMapper turnMapper;
    private ChatMessageMapper msgMapper;
    private ArtifactMapper artifactMapper;
    private PptDeckMapper pptDeckMapper;
    private TurnPersistenceManager manager;

    @BeforeAll
    static void initMybatisPlusCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, ChatConversationPO.class);
        TableInfoHelper.initTableInfo(assistant, ChatMessagePO.class);
        TableInfoHelper.initTableInfo(assistant, ChatTurnPO.class);
        TableInfoHelper.initTableInfo(assistant, ArtifactPO.class);
        TableInfoHelper.initTableInfo(assistant, PptDeckPO.class);
    }

    @BeforeEach
    void setUp() {
        convMapper = Mockito.mock(ChatConversationMapper.class);
        turnMapper = Mockito.mock(ChatTurnMapper.class);
        msgMapper = Mockito.mock(ChatMessageMapper.class);
        ToolCallLogMapper logMapper = Mockito.mock(ToolCallLogMapper.class);
        artifactMapper = Mockito.mock(ArtifactMapper.class);
        pptDeckMapper = Mockito.mock(PptDeckMapper.class);
        manager = new TurnPersistenceManager(convMapper, turnMapper, msgMapper, logMapper, artifactMapper, pptDeckMapper);
    }

    @Test
    void reconcileOrphanTurnsRecoversRunningPptDecksByProgress() {
        PptDeckPO withSlides = new PptDeckPO();
        withSlides.setId(1L);
        withSlides.setStatus(PptDeckStatusEnum.RUNNING.getCode());
        PptSlideDTO readySlide = new PptSlideDTO();
        readySlide.setPageIndex(1);
        readySlide.setStatus(PptSlideStatusEnum.READY.getCode());
        withSlides.setSlidesJson(List.of(readySlide));

        PptDeckPO withOutlineOnly = new PptDeckPO();
        withOutlineOnly.setId(2L);
        withOutlineOnly.setStatus(PptDeckStatusEnum.RUNNING.getCode());
        PptOutlineDTO outline = new PptOutlineDTO();
        PptOutlineDTO.SlideOutlineItem item = new PptOutlineDTO.SlideOutlineItem();
        item.setPageIndex(1);
        item.setTitle("封面");
        outline.setSlides(List.of(item));
        withOutlineOnly.setOutlineJson(outline);

        PptDeckPO emptyDeck = new PptDeckPO();
        emptyDeck.setId(3L);
        emptyDeck.setStatus(PptDeckStatusEnum.RUNNING.getCode());

        when(turnMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);
        when(pptDeckMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(withSlides, withOutlineOnly, emptyDeck));

        manager.reconcileOrphanTurns();

        verify(turnMapper).update(isNull(), any(LambdaUpdateWrapper.class));
        verify(pptDeckMapper, times(3)).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void validateAndBindUploadAttachmentsBackfillsNullConversationIdAndRejectsCrossUserOrCrossConv() {
        ArtifactPO draftUpload = new ArtifactPO();
        draftUpload.setId(10L);
        draftUpload.setUserId(1L);
        draftUpload.setConversationId(null);
        draftUpload.setKind(ArtifactKindEnum.UPLOAD.getCode());
        when(artifactMapper.selectById(10L)).thenReturn(draftUpload);

        List<Long> bound = manager.validateAndBindUploadAttachments(1L, 100L, List.of(10L));
        assertThat(bound).containsExactly(10L);
        verify(artifactMapper).update(isNull(), any(LambdaUpdateWrapper.class));

        ArtifactPO otherUser = new ArtifactPO();
        otherUser.setId(11L);
        otherUser.setUserId(2L);
        otherUser.setKind(ArtifactKindEnum.UPLOAD.getCode());
        when(artifactMapper.selectById(11L)).thenReturn(otherUser);

        assertThatThrownBy(() -> manager.validateAndBindUploadAttachments(1L, 100L, List.of(11L)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FORBIDDEN);

        ArtifactPO otherConv = new ArtifactPO();
        otherConv.setId(12L);
        otherConv.setUserId(1L);
        otherConv.setConversationId(200L);
        otherConv.setKind(ArtifactKindEnum.UPLOAD.getCode());
        when(artifactMapper.selectById(12L)).thenReturn(otherConv);

        assertThatThrownBy(() -> manager.validateAndBindUploadAttachments(1L, 100L, List.of(12L)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.FORBIDDEN);
    }

    @Test
    @SuppressWarnings("unchecked")
    void trunkMessageReadsAndMilestoneNoteWritePreserveOrderAndDoNotTouchTitle() {
        ChatMessagePO m2 = new ChatMessagePO();
        m2.setId(20L);
        ChatMessagePO m1 = new ChatMessagePO();
        m1.setId(10L);
        when(msgMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(m2, m1));

        List<ChatMessagePO> recent = manager.listRecentMessages(88L, 10);
        assertThat(recent).extracting(ChatMessagePO::getId).containsExactly(10L, 20L);

        List<ChatMessagePO> delta = manager.listMessagesAfterId(MessageDeltaQueryParam.of(88L, 5L, 4));
        assertThat(delta).extracting(ChatMessagePO::getId).containsExactly(10L, 20L);
        assertThat(manager.listMessagesAfterId(MessageDeltaQueryParam.of(88L, null, 4))).isEmpty();

        when(msgMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(m2));
        assertThat(manager.findLatestMessageId(88L)).isEqualTo(20L);
        when(msgMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        assertThat(manager.findLatestMessageId(88L)).isEqualTo(0L);

        Mockito.doAnswer(inv -> {
            ChatMessagePO inserted = inv.getArgument(0);
            inserted.setId(99L);
            return 1;
        }).when(msgMapper).insert(any(ChatMessagePO.class));

        Long noteId = manager.insertMilestoneNoteMessage(88L, "任务 #1 咖啡 PPT 已导出完成");
        assertThat(noteId).isEqualTo(99L);

        ArgumentCaptor<ChatMessagePO> msgCaptor = ArgumentCaptor.forClass(ChatMessagePO.class);
        verify(msgMapper).insert(msgCaptor.capture());
        assertThat(msgCaptor.getValue().getRole()).isEqualTo("assistant");
        assertThat(msgCaptor.getValue().getTurnId()).isNull();
        assertThat(msgCaptor.getValue().getFinishReason()).isEqualTo("stop");
        assertThat(msgCaptor.getValue().getBlocks()).hasSize(1);
        assertThat(msgCaptor.getValue().getBlocks().get(0)).containsEntry("type", "text");

        ArgumentCaptor<LambdaUpdateWrapper<ChatConversationPO>> convCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(convMapper).update(isNull(), convCaptor.capture());
        String sqlSet = convCaptor.getValue().getSqlSet();
        assertThat(sqlSet).contains("message_count").contains("last_message_at").doesNotContain("title");
    }
}
