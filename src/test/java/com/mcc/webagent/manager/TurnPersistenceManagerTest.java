package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.mapper.ArtifactMapper;
import com.mcc.webagent.mapper.ChannelTaskEventMapper;
import com.mcc.webagent.mapper.ChannelTaskMapper;
import com.mcc.webagent.mapper.ChatConversationMapper;
import com.mcc.webagent.mapper.ChatMessageMapper;
import com.mcc.webagent.mapper.ChatTurnMapper;
import com.mcc.webagent.mapper.PptDeckMapper;
import com.mcc.webagent.mapper.ToolCallLogMapper;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.param.MessageDeltaQueryParam;
import com.mcc.webagent.model.po.ArtifactPO;
import com.mcc.webagent.model.po.ChannelTaskEventPO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.po.ChatConversationPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.po.PptDeckPO;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
    private ChannelTaskMapper channelTaskMapper;
    private ChannelTaskEventMapper channelTaskEventMapper;
    private TurnPersistenceManager manager;

    @BeforeAll
    static void initMybatisPlusCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, ChatConversationPO.class);
        TableInfoHelper.initTableInfo(assistant, ChatMessagePO.class);
        TableInfoHelper.initTableInfo(assistant, ChatTurnPO.class);
        TableInfoHelper.initTableInfo(assistant, ArtifactPO.class);
        TableInfoHelper.initTableInfo(assistant, PptDeckPO.class);
        TableInfoHelper.initTableInfo(assistant, ChannelTaskPO.class);
        TableInfoHelper.initTableInfo(assistant, ChannelTaskEventPO.class);
    }

    @BeforeEach
    void setUp() {
        convMapper = Mockito.mock(ChatConversationMapper.class);
        turnMapper = Mockito.mock(ChatTurnMapper.class);
        msgMapper = Mockito.mock(ChatMessageMapper.class);
        ToolCallLogMapper logMapper = Mockito.mock(ToolCallLogMapper.class);
        artifactMapper = Mockito.mock(ArtifactMapper.class);
        pptDeckMapper = Mockito.mock(PptDeckMapper.class);
        channelTaskMapper = Mockito.mock(ChannelTaskMapper.class);
        channelTaskEventMapper = Mockito.mock(ChannelTaskEventMapper.class);
        WebAgentProperties props = new WebAgentProperties();
        ObjectStorageManager storageManager = Mockito.mock(ObjectStorageManager.class);
        ArtifactManager artifactManager = new ArtifactManager(artifactMapper, storageManager, props);
        PptDeckManager pptDeckManager = new PptDeckManager(pptDeckMapper, artifactManager, storageManager, props);
        ChannelTaskManager channelTaskManager = new ChannelTaskManager(channelTaskMapper, channelTaskEventMapper);
        manager = new TurnPersistenceManager(
                convMapper, turnMapper, msgMapper, logMapper, artifactManager, pptDeckManager, channelTaskManager);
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

        ChannelTaskPO orphanTask = new ChannelTaskPO();
        orphanTask.setId(901L);
        orphanTask.setChannelType("feishu");
        orphanTask.setAppId("cli_1");
        orphanTask.setChatScope("dm");
        orphanTask.setExternalChatId("ou_1");
        orphanTask.setTaskSeq(3);
        orphanTask.setMode("task");
        orphanTask.setStatus(ChannelTaskStatusEnum.RUNNING.getCode());
        orphanTask.setArchived(Boolean.FALSE);

        when(turnMapper.update(any(ChatTurnPO.class), any(LambdaUpdateWrapper.class))).thenReturn(1);
        when(pptDeckMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(withSlides, withOutlineOnly, emptyDeck));
        when(channelTaskMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(orphanTask));

        manager.reconcileOrphanTurns();
        verify(channelTaskMapper, times(1)).update(any(ChannelTaskPO.class), any(LambdaUpdateWrapper.class));
        verify(channelTaskEventMapper, times(1)).insert(any(ChannelTaskEventPO.class));

        verify(turnMapper).update(any(ChatTurnPO.class), any(LambdaUpdateWrapper.class));
        verify(pptDeckMapper, times(3)).update(any(PptDeckPO.class), any(LambdaUpdateWrapper.class));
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
        verify(artifactMapper).update(any(ArtifactPO.class), any(LambdaUpdateWrapper.class));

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
    void trunkMessageReadsPreserveChronologicalOrderAndLatestId() {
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
    }
}
