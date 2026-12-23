package com.mcc.webagent.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.PptStageEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.AgentStateManager;
import com.mcc.webagent.manager.ArtifactManager;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.mapper.ArtifactMapper;
import com.mcc.webagent.mapper.ChatConversationMapper;
import com.mcc.webagent.mapper.ChatMessageMapper;
import com.mcc.webagent.mapper.ChatTurnMapper;
import com.mcc.webagent.mapper.PptDeckMapper;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.param.CreateChannelConversationParam;
import com.mcc.webagent.model.po.ArtifactPO;
import com.mcc.webagent.model.po.ChatConversationPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.model.request.ForkConversationRequest;
import com.mcc.webagent.model.request.PromoteConversationRequest;
import com.mcc.webagent.model.vo.ConversationDetailVO;
import com.mcc.webagent.model.vo.ConversationVO;
import com.mcc.webagent.service.SiteService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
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
    private ArtifactMapper artifactMapper;
    private PptDeckMapper pptDeckMapper;
    private ObjectStorageManager storageManager;
    private SiteService siteService;
    private AgentStateManager agentStateManager;
    private ConversationServiceImpl service;

    @BeforeAll
    static void initMybatisPlusLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, ChatConversationPO.class);
        TableInfoHelper.initTableInfo(assistant, ChatMessagePO.class);
        TableInfoHelper.initTableInfo(assistant, ChatTurnPO.class);
        TableInfoHelper.initTableInfo(assistant, ArtifactPO.class);
        TableInfoHelper.initTableInfo(assistant, PptDeckPO.class);
    }

    @BeforeEach
    void setUp() {
        conversationMapper = Mockito.mock(ChatConversationMapper.class);
        messageMapper = Mockito.mock(ChatMessageMapper.class);
        turnMapper = Mockito.mock(ChatTurnMapper.class);
        artifactMapper = Mockito.mock(ArtifactMapper.class);
        pptDeckMapper = Mockito.mock(PptDeckMapper.class);
        storageManager = Mockito.mock(ObjectStorageManager.class);
        when(storageManager.defaultBucket()).thenReturn("web-agent");
        siteService = Mockito.mock(SiteService.class);
        agentStateManager = Mockito.mock(AgentStateManager.class);
        WebAgentProperties props = new WebAgentProperties();
        ArtifactManager artifactManager = new ArtifactManager(artifactMapper, storageManager, props);
        PptDeckManager pptDeckManager = new PptDeckManager(pptDeckMapper, artifactManager, storageManager, props);
        service = new ConversationServiceImpl(
                conversationMapper,
                messageMapper,
                turnMapper,
                null,
                pptDeckManager,
                siteService,
                props,
                agentStateManager,
                storageManager,
                artifactManager);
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

        verify(agentStateManager).cloneState(
                eq("1"),
                eq("chat-10"),
                eq("chat-99"),
                eq(2),
                eq(false),
                eq(List.of(m1, m2)));
        verify(siteService, never()).createForConversation(any(), any(), any());
    }

    @Test
    void promoteConversationSlicesAtAnchorMessageAndSupportsChatToWebAppOnly() {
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

        PromoteConversationRequest req = new PromoteConversationRequest();
        req.setTargetMode("task");
        req.setForkFromMessageId(202L);

        ConversationVO vo = service.promoteConversation(1L, 10L, req);

        assertThat(vo.getId()).isEqualTo(88L);
        assertThat(vo.getMode()).isEqualTo("task");
        assertThat(vo.getSiteId()).isNull();
        assertThat(vo.getForkFromMessageId()).isEqualTo(202L);
        assertThat(vo.getMessageCount()).isEqualTo(2);
        assertThat(vo.getTitle()).contains("（Task）");

        verify(messageMapper, times(2)).insert(any(ChatMessagePO.class));
        verify(agentStateManager).cloneState(
                eq("1"),
                eq("chat-10"),
                eq("chat-88"),
                eq(2),
                eq(true),
                eq(List.of(m1, m2)));

        // 严格禁止 task -> ppt、ppt -> task、task/ppt -> chat，且 Task 禁用 Fork
        ChatConversationPO taskSrc = buildConversation(60L, 1L, false);
        taskSrc.setMode("task");
        when(conversationMapper.selectById(60L)).thenReturn(taskSrc);

        assertThatThrownBy(() -> service.forkConversation(1L, 60L, new ForkConversationRequest()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Task 工作模式暂不支持 Fork");

        PromoteConversationRequest badToPpt = new PromoteConversationRequest();
        badToPpt.setTargetMode("ppt");
        assertThatThrownBy(() -> service.promoteConversation(1L, 60L, badToPpt))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("仅支持从普通对话升级派生");

        PromoteConversationRequest badToChat = new PromoteConversationRequest();
        badToChat.setTargetMode("chat");
        assertThatThrownBy(() -> service.promoteConversation(1L, 60L, badToChat))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("仅支持从普通对话升级派生");

        ChatConversationPO pptSrc = buildConversation(61L, 1L, false);
        pptSrc.setMode("ppt");
        when(conversationMapper.selectById(61L)).thenReturn(pptSrc);

        PromoteConversationRequest badPptToTask = new PromoteConversationRequest();
        badPptToTask.setTargetMode("task");
        assertThatThrownBy(() -> service.promoteConversation(1L, 61L, badPptToTask))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("仅支持从普通对话升级派生");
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

    @Test
    void forkPptConversationDeepCopiesDeckAndStreamCopiesReadyPptxToUniqueKey() {
        ChatConversationPO source = buildConversation(30L, 1L, false);
        source.setMode("ppt");
        source.setSessionId("chat-30");
        source.setTitle("年度述职");
        when(conversationMapper.selectById(30L)).thenReturn(source);
        when(messageMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        doAnswer(inv -> {
            ChatConversationPO inserted = inv.getArgument(0);
            inserted.setId(31L);
            return 1;
        }).when(conversationMapper).insert(any(ChatConversationPO.class));

        PptDeckPO srcDeck = new PptDeckPO();
        srcDeck.setId(500L);
        srcDeck.setUserId(1L);
        srcDeck.setConversationId(30L);
        srcDeck.setArtifactId(800L);
        srcDeck.setTitle("年度述职");
        srcDeck.setThemeId("dark");
        srcDeck.setStatus(PptDeckStatusEnum.READY.getCode());
        srcDeck.setStage(PptStageEnum.RENDER.getCode());
        srcDeck.setOutlineJson(new PptOutlineDTO());
        when(pptDeckMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(srcDeck);

        doAnswer(inv -> {
            PptDeckPO inserted = inv.getArgument(0);
            inserted.setId(501L);
            return 1;
        }).when(pptDeckMapper).insert(any(PptDeckPO.class));

        ArtifactPO srcArtifact = new ArtifactPO();
        srcArtifact.setId(800L);
        srcArtifact.setUserId(1L);
        srcArtifact.setKind(ArtifactKindEnum.PPT_FILE.getCode());
        srcArtifact.setStatus(ArtifactStatusEnum.READY.getDbCode());
        srcArtifact.setBucket("web-agent");
        srcArtifact.setObjectKey("ppt/1/500/v3.pptx");
        srcArtifact.setFilename("年度述职.pptx");
        srcArtifact.setContentType("application/vnd.openxmlformats-officedocument.presentationml.presentation");
        srcArtifact.setSizeBytes(4L);
        srcArtifact.setSha256("abc123");
        when(artifactMapper.selectById(800L)).thenReturn(srcArtifact);
        when(storageManager.getObject("web-agent", "ppt/1/500/v3.pptx"))
                .thenReturn(new ByteArrayInputStream(new byte[]{1, 2, 3, 4}));
        doAnswer(inv -> {
            ArtifactPO inserted = inv.getArgument(0);
            inserted.setId(801L);
            return 1;
        }).when(artifactMapper).insert(any(ArtifactPO.class));

        ConversationVO vo = service.forkConversation(1L, 30L, null);
        assertThat(vo.getId()).isEqualTo(31L);
        assertThat(vo.getMode()).isEqualTo("ppt");

        verify(storageManager).getObject("web-agent", "ppt/1/500/v3.pptx");
        verify(storageManager).putObject(
                eq("web-agent"), eq("ppt/1/501/v1.pptx"), any(InputStream.class), eq(4L), any());

        ArgumentCaptor<ArtifactPO> artCaptor = ArgumentCaptor.forClass(ArtifactPO.class);
        verify(artifactMapper).insert(artCaptor.capture());
        assertThat(artCaptor.getValue().getObjectKey()).isEqualTo("ppt/1/501/v1.pptx");
        assertThat(artCaptor.getValue().getConversationId()).isEqualTo(31L);
    }

    @Test
    void loadLatestArtifactSupportsPptGeneratingOutlineAndCrossModePptForkSuffix() {
        ChatConversationPO pptConv = buildConversation(40L, 1L, false);
        pptConv.setMode("ppt");
        pptConv.setSessionId("chat-40");
        pptConv.setTitle("架构提案");
        when(conversationMapper.selectById(40L)).thenReturn(pptConv);

        ArtifactPO generatingArt = new ArtifactPO();
        generatingArt.setId(910L);
        generatingArt.setKind(ArtifactKindEnum.PPT_FILE.getCode());
        generatingArt.setStatus(ArtifactStatusEnum.GENERATING.getDbCode());
        generatingArt.setTitle("架构提案");
        when(artifactMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(generatingArt));

        PptDeckPO deck = new PptDeckPO();
        deck.setId(600L);
        deck.setStatus(PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
        deck.setStage(PptStageEnum.OUTLINE.getCode());
        deck.setThemeId("editorial");
        deck.setRevision(1);
        when(pptDeckMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(deck);

        ConversationDetailVO detail = service.getConversationDetail(1L, 40L);
        assertThat(detail.getLatestArtifact()).isNotNull();
        assertThat(detail.getLatestArtifact().getKind()).isEqualTo(ArtifactKindEnum.PPT.getCode());
        assertThat(detail.getLatestArtifact().getStatus()).isEqualTo(ArtifactStatusEnum.GENERATING.getDbCode());
        assertThat(detail.getLatestArtifact().getMeta()).containsEntry("deckId", 600L);

        // 有条件跨模式升级：chat -> ppt 标题带 （PPT） 后缀
        ChatConversationPO chatSrc = buildConversation(41L, 1L, false);
        chatSrc.setMode("chat");
        chatSrc.setSessionId("chat-41");
        chatSrc.setTitle("需求探讨");
        when(conversationMapper.selectById(41L)).thenReturn(chatSrc);
        when(messageMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        doAnswer(inv -> {
            ChatConversationPO inserted = inv.getArgument(0);
            inserted.setId(42L);
            return 1;
        }).when(conversationMapper).insert(any(ChatConversationPO.class));

        PromoteConversationRequest req = new PromoteConversationRequest();
        req.setTargetMode("ppt");
        ConversationVO promoted = service.promoteConversation(1L, 41L, req);
        assertThat(promoted.getMode()).isEqualTo("ppt");
        assertThat(promoted.getTitle()).contains("（PPT）");
    }

    @Test
    void getConversationDetailReturnsActiveTurnWhenRunning() {
        ChatConversationPO conv = buildConversation(50L, 1L, false);
        conv.setMode("task");
        conv.setSessionId("chat-50");
        conv.setTitle("作品集构建");
        when(conversationMapper.selectById(50L)).thenReturn(conv);

        ChatTurnPO runningTurn = new ChatTurnPO();
        runningTurn.setId(777L);
        runningTurn.setConversationId(50L);
        runningTurn.setStatus("RUNNING");
        when(turnMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(runningTurn);

        ConversationDetailVO detail = service.getConversationDetail(1L, 50L);
        assertThat(detail.getActiveTurn()).isNotNull();
        assertThat(detail.getActiveTurn().getTurnId()).isEqualTo(777L);
        assertThat(detail.getActiveTurn().getStatus()).isEqualTo("RUNNING");

        // 无活跃轮次时返回 null
        when(turnMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        ConversationDetailVO idleDetail = service.getConversationDetail(1L, 50L);
        assertThat(idleDetail.getActiveTurn()).isNull();
    }

    @Test
    void createChannelConversationPersistsSourceChannelScopeAndAgentUserKey() {
        doAnswer(inv -> {
            ChatConversationPO inserted = inv.getArgument(0);
            inserted.setId(301L);
            return 1;
        }).when(conversationMapper).insert(any(ChatConversationPO.class));

        ConversationDTO created = service.createChannelConversation(CreateChannelConversationParam.builder()
                .ownerUserId(900L)
                .mode(AgentModeEnum.CHAT)
                .title("飞书群聊讨论")
                .sourceChannel(ChannelTypeEnum.FEISHU)
                .sourceScope(ChannelChatScopeEnum.GROUP)
                .agentUserKey("group:feishu:oc_88")
                .build());

        assertThat(created.getId()).isEqualTo(301L);
        assertThat(created.getSourceChannel()).isEqualTo("feishu");
        assertThat(created.getSourceScope()).isEqualTo("group");
        assertThat(created.resolveAgentUserKey()).isEqualTo("group:feishu:oc_88");
        assertThat(created.isGroupScope()).isTrue();
    }

    @Test
    void getConversationDetailAggregatesSessionTelemetryAndGetMessagesHydratesUsageInSingleBatchQuery() {
        ChatConversationPO conv = buildConversation(60L, 1L, false);
        conv.setMode("chat");
        conv.setSessionId("chat-60");
        conv.setTitle("用量回显会话");
        when(conversationMapper.selectById(60L)).thenReturn(conv);

        com.mcc.webagent.model.dto.TurnTelemetryDTO t1Dto = new com.mcc.webagent.model.dto.TurnTelemetryDTO();
        t1Dto.setLlmMs(3200L);
        t1Dto.setToolMs(800L);
        t1Dto.setTtftMs(600L);
        t1Dto.setTtftSteps(1);
        t1Dto.setDecodeMs(2600L);
        t1Dto.setDecodeTokens(200);
        t1Dto.setContextTokens(90_400);
        t1Dto.setContextWindow(1_000_000);
        t1Dto.setContextBreakdown(new com.mcc.webagent.model.dto.ContextBreakdownDTO(8_700, 9_900, 71_700));

        ChatTurnPO doneTurn = new ChatTurnPO();
        doneTurn.setId(801L);
        doneTurn.setConversationId(60L);
        doneTurn.setStatus("DONE");
        doneTurn.setPromptTokens(2_506_467);
        doneTurn.setCompletionTokens(23_620);
        doneTurn.setCachedTokens(2_411_392);
        doneTurn.setCacheCreationTokens(0);
        doneTurn.setReasoningTokens(1_200);
        doneTurn.setStepCount(12);
        doneTurn.setElapsedMs(4000L);
        doneTurn.setRewound(Boolean.FALSE);
        doneTurn.setTelemetry(t1Dto);

        ChatTurnPO runningTurn = new ChatTurnPO();
        runningTurn.setId(802L);
        runningTurn.setConversationId(60L);
        runningTurn.setStatus("RUNNING");
        runningTurn.setPromptTokens(500);
        runningTurn.setCompletionTokens(100);
        runningTurn.setStepCount(1);

        when(turnMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(runningTurn);
        when(turnMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(doneTurn, runningTurn));

        ConversationDetailVO detail = service.getConversationDetail(1L, 60L);
        assertThat(detail.getTelemetry()).isNotNull();
        assertThat(detail.getTelemetry().getTurns()).isEqualTo(1);
        assertThat(detail.getTelemetry().getSteps()).isEqualTo(12);
        assertThat(detail.getTelemetry().getTotalTokens()).isEqualTo(2_530_087L);
        assertThat(detail.getTelemetry().getUncachedInputTokens()).isEqualTo(95_075L);
        assertThat(detail.getTelemetry().getCacheReadTokens()).isEqualTo(2_411_392L);
        assertThat(detail.getTelemetry().getOutputTokens()).isEqualTo(23_620L);
        assertThat(detail.getTelemetry().getContext()).isNotNull();
        assertThat(detail.getTelemetry().getContext().getUsedTokens()).isEqualTo(90_400);
        assertThat(detail.getTelemetry().getContext().getBreakdown().getSystemTokens()).isEqualTo(8_700);

        ChatMessagePO userMsg = buildMessage(1001L, 60L, 801L, "user", "你好");
        ChatMessagePO assistantMsg = buildMessage(1002L, 60L, 801L, "assistant", "你好呀");
        when(messageMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(assistantMsg, userMsg));
        when(turnMapper.selectBatchIds(any())).thenReturn(List.of(doneTurn));

        var page = service.getMessages(new com.mcc.webagent.model.param.MessageQueryParam(1L, 60L, null, 20));
        assertThat(page.getItems()).hasSize(2);
        assertThat(page.getItems().get(0).getUsage()).isNull();
        assertThat(page.getItems().get(1).getUsage()).isNotNull();
        assertThat(page.getItems().get(1).getUsage().getPromptTokens()).isEqualTo(2_506_467);
        assertThat(page.getItems().get(1).getUsage().getCachedTokens()).isEqualTo(2_411_392);
        assertThat(page.getItems().get(1).getUsage().getStepCount()).isEqualTo(12);
        verify(turnMapper, Mockito.times(1)).selectBatchIds(any());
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
