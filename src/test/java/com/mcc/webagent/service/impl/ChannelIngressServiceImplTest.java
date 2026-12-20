package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.event.TurnCompletionCallback;
import com.mcc.webagent.agent.event.TurnCompletionResult;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.manager.SkillRepositoryManager;
import com.mcc.webagent.channel.router.ChannelRouteDecision;
import com.mcc.webagent.cache.CacheService;
import com.mcc.webagent.channel.router.ChannelRouter;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelIdentityScopeEnum;
import com.mcc.webagent.common.enums.ChannelRouteActionEnum;
import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.MessageRoleEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.PptStageEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.AgentStateManager;
import com.mcc.webagent.manager.ChannelBindingManager;
import com.mcc.webagent.manager.ChannelTaskManager;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.model.dto.ArtifactDownloadDTO;
import com.mcc.webagent.model.dto.ChannelBindConsumeResultDTO;
import com.mcc.webagent.model.dto.ChannelInboundAttachmentDTO;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.dto.ChannelOutboundReplyDTO;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.param.ChannelBindByCodeParam;
import com.mcc.webagent.model.param.ChannelFileReplyParam;
import com.mcc.webagent.model.param.ChannelTaskCreateParam;
import com.mcc.webagent.model.param.CreateChannelConversationParam;
import com.mcc.webagent.model.param.InternalSubmitTurnParam;
import com.mcc.webagent.model.param.MessageDeltaQueryParam;
import com.mcc.webagent.model.param.SiteVersionParam;
import com.mcc.webagent.model.po.ChannelConversationBindingPO;
import com.mcc.webagent.model.po.ChannelTaskEventPO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.po.ChannelUserIdentityPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.ChatTurnPO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.model.po.UserPO;
import com.mcc.webagent.model.vo.ArtifactUploadVO;
import com.mcc.webagent.model.vo.PublishResultVO;
import com.mcc.webagent.model.vo.SubmitTurnVO;
import com.mcc.webagent.service.ArtifactService;
import com.mcc.webagent.service.ChannelBindService;
import com.mcc.webagent.service.ConversationService;
import com.mcc.webagent.service.PublishService;
import com.mcc.webagent.service.SiteService;
import com.mcc.webagent.service.TurnService;
import com.mcc.webagent.strategy.channel.ChannelAdapterExecutor;
import com.mcc.webagent.strategy.channel.ChannelAdapterStrategy;
import com.mcc.webagent.strategy.channel.delivery.ChannelDeliveryExecutor;
import com.mcc.webagent.strategy.channel.delivery.ChatDeliveryStrategy;
import com.mcc.webagent.strategy.channel.delivery.PptDeliveryStrategy;
import com.mcc.webagent.strategy.channel.delivery.TaskDeliveryStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * {@link ChannelIngressServiceImpl} SuperAgent 主干-分支双轨全链路编排单元测试：
 * 覆盖常驻主干不覆盖与并发不阻塞、主干 {@code <recent_channel_tasks>} 单一真相源注入、
 * Inline/Delta 上下文注入、多作品任务卡严格分家、分支里程碑仅写 {@code channel_task}、
 * {@code /tasks}、{@code /publish #seq}、JVM 120s {@code CLARIFY} 续接、{@code /new} 彻底重置，
 * 以及全部安全隔离与交付回归场景。
 *
 * @author web-agent
 * @since 2026-12-05
 */
class ChannelIngressServiceImplTest {

    private static final Long GROUP_BOT_USER_ID = 900L;

    private WebAgentProperties properties;
    private JwtUtils jwtUtils;
    private ChannelAdapterStrategy qqStrategy;
    private ChannelAdapterStrategy feishuStrategy;
    private ChannelAdapterExecutor adapterExecutor;
    private ModelFactory modelFactory;
    private ChannelRouter channelRouter;
    private ChannelDeliveryExecutor deliveryExecutor;
    private ChannelTaskCoordinator taskCoordinator;
    private ChannelBindService channelBindService;
    private ChannelBindingManager channelBindingManager;
    private ChannelTaskManager channelTaskManager;
    private UserAccountManager userAccountManager;
    private ConversationService conversationService;
    private TurnService turnService;
    private TurnPersistenceManager turnPersistenceManager;
    private PptDeckManager pptDeckManager;
    private ArtifactService artifactService;
    private SiteService siteService;
    private PublishService publishService;
    private CacheService cacheService;
    private ChannelIngressServiceImpl ingressService;

    private final AtomicInteger taskSeqCounter = new AtomicInteger(0);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        taskSeqCounter.set(0);

        properties = new WebAgentProperties();
        properties.getChannel().setPublicBaseUrl("https://www.epsilon.beauty");
        properties.getChannel().setGroupBotUserId(GROUP_BOT_USER_ID);
        properties.getChannel().setAllowUnboundGroupChat(true);
        properties.getChannel().setGroupHourlyChatLimit(60);
        properties.getChannel().setGroupHourlyPptLimit(5);
        properties.getChannel().setGroupHourlyTaskLimit(3);
        properties.getChannel().getRouter().setEnabled(true);
        properties.getChannel().getQqBot().setEnabled(true);
        properties.getChannel().getQqBot().setAppId("qq_app_1");
        properties.getChannel().getQqBot().setClientSecret("qq_secret_1");
        properties.getChannel().getFeishu().setEnabled(true);
        properties.getChannel().getFeishu().setAppId("cli_fs_1");
        properties.getChannel().getFeishu().setAppSecret("fs_secret_1");

        jwtUtils = new JwtUtils(properties);
        jwtUtils.init();

        qqStrategy = mock(ChannelAdapterStrategy.class);
        when(qqStrategy.channelType()).thenReturn(ChannelTypeEnum.QQ_BOT);
        when(qqStrategy.prefersPublicFileUrl(argThat(url -> url != null && url.startsWith("https://"))))
                .thenReturn(true);

        feishuStrategy = mock(ChannelAdapterStrategy.class);
        when(feishuStrategy.channelType()).thenReturn(ChannelTypeEnum.FEISHU);

        adapterExecutor = new ChannelAdapterExecutor(List.of(qqStrategy, feishuStrategy), properties);
        modelFactory = mock(ModelFactory.class);
        when(modelFactory.resolveFirstAvailable(any(String[].class))).thenReturn(Optional.empty());
        SkillRepositoryManager skillRepositoryManager = mock(SkillRepositoryManager.class);
        when(skillRepositoryManager.listEnabledSkills()).thenReturn(List.of());
        channelRouter = spy(new ChannelRouter(modelFactory, properties, skillRepositoryManager));

        channelBindService = mock(ChannelBindService.class);
        channelBindingManager = mock(ChannelBindingManager.class);
        channelTaskManager = mock(ChannelTaskManager.class);
        doCallRealMethod().when(channelTaskManager).recordMilestone(any(), any());
        when(channelTaskManager.listRecentActiveTasks(any(), anyInt())).thenReturn(List.of());
        when(channelTaskManager.listRecentWindowEvents(any(), anyList(), anyInt())).thenReturn(List.of());
        when(channelTaskManager.insertTask(any())).thenAnswer(inv -> {
            ChannelTaskCreateParam p = inv.getArgument(0);
            int seq = taskSeqCounter.incrementAndGet();
            ChannelTaskPO po = new ChannelTaskPO();
            po.setId(seq * 100L);
            po.setChannelType(p.getChannelType());
            po.setAppId(p.getAppId());
            po.setChatScope(p.getChatScope());
            po.setExternalChatId(p.getExternalChatId());
            po.setTaskSeq(seq);
            po.setOwnerUserId(p.getOwnerUserId());
            po.setCreatorExternalUid(p.getCreatorExternalUid());
            po.setCreatorLabel(p.getCreatorLabel());
            po.setMode(p.getMode());
            po.setConversationId(p.getConversationId());
            po.setTitle(p.getTitle());
            po.setStatus(p.getStatus());
            po.setLastTrunkMsgId(p.getLastTrunkMsgId());
            po.setArchived(Boolean.FALSE);
            po.setUpdatedAt(OffsetDateTime.now());
            return po;
        });

        userAccountManager = mock(UserAccountManager.class);
        conversationService = mock(ConversationService.class);
        turnService = mock(TurnService.class);
        turnPersistenceManager = mock(TurnPersistenceManager.class);
        when(turnPersistenceManager.listRecentMessages(anyLong(), anyInt())).thenReturn(List.of());
        when(turnPersistenceManager.listMessagesAfterId(any())).thenReturn(List.of());
        when(turnPersistenceManager.findLatestMessageId(anyLong())).thenReturn(0L);

        pptDeckManager = mock(PptDeckManager.class);
        artifactService = mock(ArtifactService.class);
        siteService = mock(SiteService.class);
        publishService = mock(PublishService.class);

        cacheService = mock(CacheService.class);
        when(cacheService.hIncrement(anyString(), anyString(), eq(1L), eq(Duration.ofHours(2)))).thenReturn(1L);

        deliveryExecutor = new ChannelDeliveryExecutor(
                List.of(
                        new ChatDeliveryStrategy(),
                        new TaskDeliveryStrategy(properties, jwtUtils, artifactService, channelTaskManager),
                        new PptDeliveryStrategy(properties, jwtUtils, pptDeckManager, artifactService, channelTaskManager)),
                channelTaskManager);
        taskCoordinator = new ChannelTaskCoordinator(
                properties,
                pptDeckManager,
                conversationService,
                siteService,
                publishService,
                channelTaskManager);

        UserPO groupBotUser = new UserPO();
        groupBotUser.setId(GROUP_BOT_USER_ID);
        groupBotUser.setNickname("EpsilonGroupBot");
        when(userAccountManager.findActiveUserById(GROUP_BOT_USER_ID)).thenReturn(groupBotUser);

        UserPO dmUser18 = new UserPO();
        dmUser18.setId(18L);
        dmUser18.setNickname("AliceDM");
        when(userAccountManager.findActiveUserById(18L)).thenReturn(dmUser18);

        when(turnService.submitInternalTurn(any())).thenReturn(new SubmitTurnVO(1001L, "RUNNING"));

        ingressService = new ChannelIngressServiceImpl(
                properties,
                adapterExecutor,
                channelRouter,
                deliveryExecutor,
                taskCoordinator,
                channelBindService,
                channelBindingManager,
                channelTaskManager,
                userAccountManager,
                conversationService,
                turnService,
                turnPersistenceManager,
                cacheService,
                new com.mcc.webagent.manager.ChannelAttachmentManager(artifactService));
    }

    // ==================== SuperAgent 双轨与单一真相源核心测试 ====================

    @Test
    void trunkNeverOverwrittenAndUnboundGroupChatInjectsRecentTasksConcurrentlyWithRunningBranch() {
        // 1. 群窗口已有常驻主干 CHAT 500L，且正在运行任务 #1 (PPT, convId=601)
        ChannelConversationBindingPO binding = new ChannelConversationBindingPO();
        binding.setId(10L);
        binding.setTrunkConversationId(500L);
        when(channelBindingManager.findChatBinding(any())).thenReturn(binding);

        ConversationDTO trunkConv = groupConv(500L, AgentModeEnum.CHAT, "group:qq_bot:grp9");
        when(conversationService.findOwnedConversation(GROUP_BOT_USER_ID, 500L)).thenReturn(trunkConv);

        ChannelTaskPO runningPptTask = taskPo(1, AgentModeEnum.PPT, 601L, "咖啡发布会", ChannelTaskStatusEnum.RUNNING, 20L);
        when(channelTaskManager.listRecentActiveTasks(any(), anyInt())).thenReturn(List.of(runningPptTask));

        // 2. 未绑定群友在 task#1 运行期间发送普通闲聊
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(null);
        ChannelInboundMessageDTO guestChat = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_trunk_concurrent_1")
                .messageId("msg_tc1")
                .externalChatId("grp9")
                .externalGroupId("grp9")
                .externalUserId("m_guest")
                .externalNickname("路人甲")
                .textContent("中午吃什么好？")
                .build();

        ingressService.handleInbound(guestChat);

        // 校验：直通常驻主干 500L、注入 <recent_channel_tasks> 并安全拼接群发言人前缀、默认开启思考+联网搜索、走 Redis Hash 频控
        verify(conversationService, never()).createChannelConversation(any());
        verifyNoInteractions(modelFactory);
        verify(cacheService).hIncrement(
                matches("^channel:group:limit:\\d{10}:qq_bot:grp9$"), eq("chat"), eq(1L), eq(Duration.ofHours(2)));

        ArgumentCaptor<InternalSubmitTurnParam> turnCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(turnCaptor.capture());
        assertEquals(500L, turnCaptor.getValue().getConversationId());
        assertEquals(Boolean.TRUE, turnCaptor.getValue().getEnableThinking());
        assertEquals(Boolean.TRUE, turnCaptor.getValue().getEnableWebSearch());
        assertNotNull(turnCaptor.getValue().getPromptPrefix());
        assertTrue(turnCaptor.getValue().getPromptPrefix().contains("<recent_channel_tasks>"));
        assertTrue(turnCaptor.getValue().getPromptPrefix().contains("#1 | PPT | 咖啡发布会 | RUNNING"));
        assertTrue(turnCaptor.getValue().getPromptPrefix().endsWith("[发言人: 路人甲] "));
        verify(qqStrategy, never()).sendTextReply(any());

        // 3. 若已绑定成员对仍在运行的 #1 再次提交冲突 → 礼貌提示任务 #1 仍在处理中且可继续对话
        clearInvocations(turnService, qqStrategy);
        ChannelUserIdentityPO boundAlice = new ChannelUserIdentityPO();
        boundAlice.setUserId(18L);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(boundAlice);
        ConversationDTO pptConv = groupConv(601L, AgentModeEnum.PPT, "group:qq_bot:grp9");
        when(conversationService.findOwnedConversation(GROUP_BOT_USER_ID, 601L)).thenReturn(pptConv);
        doReturn(ChannelRouteDecision.continueTask(1, "把咖啡 PPT 换个主题"))
                .when(channelRouter).route(argThat(p -> "把咖啡 PPT 换个主题".equals(p.getRawText()) && p.isAllowLlmRouter()));
        when(turnService.submitInternalTurn(any()))
                .thenThrow(BusinessException.of(ErrorCodeEnum.TURN_ACTIVE_CONFLICT));

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_branch_busy")
                .messageId("msg_busy")
                .externalChatId("grp9")
                .externalGroupId("grp9")
                .externalUserId("m_alice")
                .textContent("把咖啡 PPT 换个主题")
                .build());

        verify(qqStrategy).sendTextReply(argThat(r ->
                r.getText().contains("#1") && r.getText().contains("仍在处理中") && r.getText().contains("对话")));

        // 4. 存在活跃 WEB_APP 任务期间，未绑定群友发 /publish #2 被拒，发普通闲聊仍直通主干 500L
        clearInvocations(turnService, qqStrategy, modelFactory);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(null);
        doReturn(new SubmitTurnVO(1002L, "RUNNING")).when(turnService).submitInternalTurn(any());
        ChannelTaskPO webTask = taskPo(2, AgentModeEnum.TASK, 602L, "咖啡报名页", ChannelTaskStatusEnum.PREVIEW, 20L);
        when(channelTaskManager.listRecentActiveTasks(any(), anyInt())).thenReturn(List.of(webTask, runningPptTask));

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_unbound_web_pub")
                .messageId("msg_uwp")
                .externalChatId("grp9")
                .externalGroupId("grp9")
                .externalUserId("m_guest")
                .textContent("/publish #2")
                .build());
        verify(qqStrategy).sendTextReply(argThat(r -> r.getText().contains("/bind")));
        verifyNoInteractions(publishService, turnService, modelFactory);

        clearInvocations(qqStrategy);
        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_unbound_web_chat")
                .messageId("msg_uwc")
                .externalChatId("grp9")
                .externalGroupId("grp9")
                .externalUserId("m_guest")
                .externalNickname("路人乙")
                .textContent("明天几点开会？")
                .build());
        verify(turnService).submitInternalTurn(argThat(p -> Long.valueOf(500L).equals(p.getConversationId())));
        verifyNoInteractions(modelFactory);
        verify(qqStrategy, never()).sendTextReply(any());
    }

    @Test
    void newBranchInjectsInlineTrunkContextWithoutPollutingStoredUserContent() {
        ChannelConversationBindingPO binding = new ChannelConversationBindingPO();
        binding.setId(11L);
        binding.setTrunkConversationId(500L);
        when(channelBindingManager.findChatBinding(any())).thenReturn(binding);

        ConversationDTO trunkConv = groupConv(500L, AgentModeEnum.CHAT, "group:qq_bot:grp9");
        when(conversationService.findOwnedConversation(GROUP_BOT_USER_ID, 500L)).thenReturn(trunkConv);

        ChatMessagePO m1 = userMsgWithSender(101L, "产品Alice", "下周五在上海办秋季手冲咖啡发布会");
        ChatMessagePO m2 = assistantMsg(102L, "好的，重点可放在云南瑰夏与联名盲盒。");
        when(turnPersistenceManager.listRecentMessages(eq(500L), anyInt())).thenReturn(List.of(m1, m2));
        when(turnPersistenceManager.findLatestMessageId(500L)).thenReturn(102L);

        ChannelUserIdentityPO boundAlice = new ChannelUserIdentityPO();
        boundAlice.setUserId(18L);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(boundAlice);

        ConversationDTO newPptBranch = groupConv(601L, AgentModeEnum.PPT, "group:qq_bot:grp9");
        when(conversationService.createChannelConversation(any())).thenReturn(newPptBranch);

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_inline_ctx")
                .messageId("msg_ic1")
                .externalChatId("grp9")
                .externalGroupId("grp9")
                .externalUserId("m_alice")
                .textContent("/ppt 咖啡发布会方案")
                .build());

        // 校验：新建 PPT 分支会话，绝不覆盖 trunk_conversation_id，群 PPT 频控写 Hash field "ppt"
        verify(channelBindingManager, never()).upsertTrunkBinding(any());
        verify(cacheService).hIncrement(
                matches("^channel:group:limit:\\d{10}:qq_bot:grp9$"), eq("ppt"), eq(1L), eq(Duration.ofHours(2)));

        ArgumentCaptor<ChannelTaskCreateParam> taskCaptor = ArgumentCaptor.forClass(ChannelTaskCreateParam.class);
        verify(channelTaskManager).insertTask(taskCaptor.capture());
        assertEquals(601L, taskCaptor.getValue().getConversationId());
        assertEquals(102L, taskCaptor.getValue().getLastTrunkMsgId());
        assertEquals(AgentModeEnum.PPT.getCode(), taskCaptor.getValue().getMode());

        ArgumentCaptor<InternalSubmitTurnParam> turnCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(turnCaptor.capture());
        InternalSubmitTurnParam submitted = turnCaptor.getValue();
        assertEquals("咖啡发布会方案", submitted.getContent(), "落库用户正文不得混入上下文标签");
        assertFalse(submitted.getContent().contains("<channel_recent_context>"));
        assertNotNull(submitted.getPromptPrefix());
        assertTrue(submitted.getPromptPrefix().contains("<channel_recent_context>"));
        assertTrue(submitted.getPromptPrefix().contains("[发言人: 产品Alice] 下周五在上海办秋季手冲咖啡发布会"));
        assertTrue(submitted.getPromptPrefix().contains("云南瑰夏"));
        assertTrue(submitted.getPromptPrefix().endsWith("[发言人: AliceDM] "));
    }

    @Test
    void twoDifferentTopicsSplitIntoSeparateBranchesAndContinueInjectsTrunkDelta() {
        ChannelConversationBindingPO binding = new ChannelConversationBindingPO();
        binding.setId(12L);
        binding.setTrunkConversationId(500L);
        when(channelBindingManager.findChatBinding(any())).thenReturn(binding);
        ConversationDTO trunkConv = groupConv(500L, AgentModeEnum.CHAT, "group:feishu:oc_grp1");
        when(conversationService.findOwnedConversation(GROUP_BOT_USER_ID, 500L)).thenReturn(trunkConv);

        ChannelUserIdentityPO boundAlice = new ChannelUserIdentityPO();
        boundAlice.setUserId(18L);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(boundAlice);

        // 已有任务 #1（咖啡 PPT，convId=601, lastTrunkMsgId=10）
        ChannelTaskPO coffeeTask = taskPo(1, AgentModeEnum.PPT, 601L, "咖啡品牌发布会", ChannelTaskStatusEnum.READY, 10L);
        when(channelTaskManager.listRecentActiveTasks(any(), anyInt())).thenReturn(List.of(coffeeTask));

        // 1. Router 判全新主题 START_PPT「四六级考试指导」→ 必须新建分支 602L 与新任务卡，绝不覆盖 #1
        doReturn(ChannelRouteDecision.of(ChannelRouteActionEnum.START_PPT, "再帮我做一份四六级考试指导 PPT"))
                .when(channelRouter).route(argThat(p -> "再帮我做一份四六级考试指导 PPT".equals(p.getRawText()) && p.isAllowLlmRouter()));
        ConversationDTO cetPptBranch = groupConv(602L, AgentModeEnum.PPT, "group:feishu:oc_grp1");
        when(conversationService.createChannelConversation(any())).thenReturn(cetPptBranch);
        when(turnPersistenceManager.findLatestMessageId(500L)).thenReturn(15L);

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_topic_2")
                .messageId("om_t2")
                .externalChatId("oc_grp1")
                .externalGroupId("oc_grp1")
                .externalUserId("ou_alice")
                .textContent("再帮我做一份四六级考试指导 PPT")
                .build());

        verify(conversationService).createChannelConversation(argThat(p -> p.getMode() == AgentModeEnum.PPT));
        verify(channelTaskManager).insertTask(argThat(p -> Long.valueOf(602L).equals(p.getConversationId())));
        verify(turnService).submitInternalTurn(argThat(p -> Long.valueOf(602L).equals(p.getConversationId())));

        // 2. Router 判 CONTINUE_TASK(1) 修改咖啡 PPT → 必须复用 601L 并注入 <recent_trunk_delta>，同时推进 lastTrunkMsgId
        clearInvocations(turnService, conversationService, channelTaskManager);
        ChannelTaskPO cetTask = taskPo(2, AgentModeEnum.PPT, 602L, "四六级考试指导", ChannelTaskStatusEnum.RUNNING, 15L);
        when(channelTaskManager.listRecentActiveTasks(any(), anyInt())).thenReturn(List.of(cetTask, coffeeTask));
        doReturn(ChannelRouteDecision.continueTask(1, "把咖啡 PPT 加上最新定价"))
                .when(channelRouter).route(argThat(p -> "把咖啡 PPT 加上最新定价".equals(p.getRawText()) && p.isAllowLlmRouter()));

        ConversationDTO coffeeBranch = groupConv(601L, AgentModeEnum.PPT, "group:feishu:oc_grp1");
        when(conversationService.findOwnedConversation(GROUP_BOT_USER_ID, 601L)).thenReturn(coffeeBranch);

        ChatMessagePO deltaMsg = userMsgWithSender(14L, "运营Bob", "刚刚定了新品售价 28 元");
        when(turnPersistenceManager.listMessagesAfterId(MessageDeltaQueryParam.of(500L, 10L, 4)))
                .thenReturn(List.of(deltaMsg));
        when(turnPersistenceManager.findLatestMessageId(500L)).thenReturn(16L);

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_cont_1")
                .messageId("om_c1")
                .externalChatId("oc_grp1")
                .externalGroupId("oc_grp1")
                .externalUserId("ou_alice")
                .textContent("把咖啡 PPT 加上最新定价")
                .build());

        verify(conversationService, never()).createChannelConversation(any());
        verify(channelTaskManager).updateTaskProgress(argThat(u ->
                Long.valueOf(coffeeTask.getId()).equals(u.getTaskId())
                        && ChannelTaskStatusEnum.RUNNING.getCode().equals(u.getStatus())
                        && u.getLatestSummary() != null && u.getLatestSummary().contains("收到指令：把咖啡 PPT 加上最新定价")
                        && Long.valueOf(16L).equals(u.getLastTrunkMsgId())));
        verify(channelTaskManager).insertEventForTask(
                eq(coffeeTask),
                eq(ChannelTaskEventTypeEnum.CONTINUED),
                any(),
                argThat(s -> s != null && s.contains("收到指令：把咖啡 PPT 加上最新定价")));

        ArgumentCaptor<InternalSubmitTurnParam> contCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(contCaptor.capture());
        assertEquals(601L, contCaptor.getValue().getConversationId());
        assertEquals("把咖啡 PPT 加上最新定价", contCaptor.getValue().getContent());
        assertTrue(contCaptor.getValue().getPromptPrefix().contains("<recent_trunk_delta>"));
        assertTrue(contCaptor.getValue().getPromptPrefix().contains("刚刚定了新品售价 28 元"));
    }

    @Test
    void branchMilestonesUpdateOnlyChannelTaskAndTrunkChatInjectsRecentChannelTasks() {
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(18L);
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(dmIdentity);

        ChannelConversationBindingPO binding = new ChannelConversationBindingPO();
        binding.setId(20L);
        binding.setTrunkConversationId(500L);
        when(channelBindingManager.findChatBinding(any())).thenReturn(binding);

        ConversationDTO trunkConv = dmConv(500L, 18L, AgentModeEnum.CHAT);
        when(conversationService.findOwnedConversation(18L, 500L)).thenReturn(trunkConv);

        ConversationDTO pptBranch = dmConv(701L, 18L, AgentModeEnum.PPT);
        when(conversationService.createChannelConversation(any())).thenReturn(pptBranch);

        // 1. 启动 PPT 任务 #1
        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_wb_1")
                .messageId("om_wb1")
                .externalChatId("oc_dm1")
                .externalUserId("ou_alice")
                .textContent("/ppt 年度复盘")
                .build());

        ArgumentCaptor<InternalSubmitTurnParam> pptTurnCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(pptTurnCaptor.capture());
        TurnCompletionCallback pptCallback = pptTurnCaptor.getValue().getCompletionCallback();

        // 2. PPT 大纲完成 → 仅更新 channel_task 为 OUTLINE_DRAFT，零主干消息/状态写入
        PptDeckPO draftDeck = sampleDeck(701L, 77L, PptDeckStatusEnum.OUTLINE_DRAFT, PptStageEnum.OUTLINE);
        when(pptDeckManager.findByConversationId(701L)).thenReturn(draftDeck);

        pptCallback.onComplete(new TurnCompletionResult(
                701L, 1001L, AgentModeEnum.PPT, TurnStatusEnum.DONE, null,
                "大纲完成", null, null, 77L, "outline"));

        verify(channelTaskManager).updateTaskProgress(argThat(u ->
                ChannelTaskStatusEnum.OUTLINE_DRAFT.getCode().equals(u.getStatus())
                        && "年度复盘".equals(u.getTitle())
                        && u.getLatestSummary() != null && u.getLatestSummary().contains("年度复盘")));

        // 3. PPT READY 完成 → 仅更新 channel_task 为 READY 并记录签名下载链接
        clearInvocations(channelTaskManager);
        when(artifactService.openPublicSignedDownload(77L)).thenReturn(new ArtifactDownloadDTO(
                77L, "年度复盘.pptx", PptDeckManager.PPTX_CONTENT_TYPE, 4L,
                new ByteArrayInputStream("PPTX".getBytes(StandardCharsets.UTF_8))));

        pptCallback.onComplete(new TurnCompletionResult(
                701L, 1002L, AgentModeEnum.PPT, TurnStatusEnum.DONE, null,
                "渲染完成", null, null, 77L, "ready"));

        verify(channelTaskManager).updateTaskProgress(argThat(u ->
                ChannelTaskStatusEnum.READY.getCode().equals(u.getStatus())
                        && u.getPublicUrl() != null && u.getPublicUrl().contains("/api/artifacts/77/public-download/")));

        // 4. Task 网页 v1 预览构建就绪 → 仅更新 channel_task 为 PREVIEW
        clearInvocations(turnService, channelTaskManager);
        ConversationDTO webBranch = dmConv(702L, 18L, AgentModeEnum.TASK);
        when(conversationService.createChannelConversation(any())).thenReturn(webBranch);

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_wb_web1")
                .messageId("om_wbw1")
                .externalChatId("oc_dm1")
                .externalUserId("ou_alice")
                .textContent("/task 咖啡品鉴报名页")
                .build());

        ArgumentCaptor<InternalSubmitTurnParam> webTurnCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(webTurnCaptor.capture());
        webTurnCaptor.getValue().getCompletionCallback().onComplete(new TurnCompletionResult(
                702L, 1003L, AgentModeEnum.TASK, TurnStatusEnum.DONE, null,
                "构建完成", 88L, 1, null, null));

        verify(channelTaskManager).updateTaskProgress(argThat(u ->
                ChannelTaskStatusEnum.PREVIEW.getCode().equals(u.getStatus())
                        && u.getLatestSummary() != null && u.getLatestSummary().contains("v1")));

        // 5. 下一次主干 Chat 轮次：自动把最新 channel_task 列表注入 <recent_channel_tasks> 前缀（单一真相源）
        clearInvocations(turnService);
        ChannelTaskPO readyPpt = taskPo(1, AgentModeEnum.PPT, 701L, "年度复盘", ChannelTaskStatusEnum.READY, 0L);
        readyPpt.setPublicUrl("https://www.epsilon.beauty/api/artifacts/77/public-download/999/sig/deck-77.pptx");
        ChannelTaskPO previewWeb = taskPo(2, AgentModeEnum.TASK, 702L, "咖啡品鉴报名页", ChannelTaskStatusEnum.PREVIEW, 0L);
        previewWeb.setLatestSummary("预览版 v1 已就绪（尚未发布）");
        when(channelTaskManager.listRecentActiveTasks(any(), anyInt())).thenReturn(List.of(previewWeb, readyPpt));
        doReturn(ChannelRouteDecision.directChat("刚才做的 PPT 和网页进展如何？"))
                .when(channelRouter).route(argThat(p -> "刚才做的 PPT 和网页进展如何？".equals(p.getRawText()) && p.isAllowLlmRouter()));

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_wb_chat_with_tasks")
                .messageId("om_wbc1")
                .externalChatId("oc_dm1")
                .externalUserId("ou_alice")
                .textContent("刚才做的 PPT 和网页进展如何？")
                .build());

        ArgumentCaptor<InternalSubmitTurnParam> trunkChatCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(trunkChatCaptor.capture());
        assertEquals(500L, trunkChatCaptor.getValue().getConversationId());
        assertEquals("刚才做的 PPT 和网页进展如何？", trunkChatCaptor.getValue().getContent());
        String prefix = trunkChatCaptor.getValue().getPromptPrefix();
        assertNotNull(prefix);
        assertTrue(prefix.startsWith("<recent_channel_tasks>\n"));
        assertTrue(prefix.endsWith("\n</recent_channel_tasks>\n\n"));
        assertTrue(prefix.contains("#1 | PPT | 年度复盘 | READY"));
        assertTrue(prefix.contains("deck-77.pptx"));
        assertTrue(prefix.contains("#2 | TASK | 咖啡品鉴报名页 | PREVIEW"));

        // 6. 无活跃任务时，DM 主干 Chat 不附加空标签前缀（promptPrefix == null）
        clearInvocations(turnService);
        when(channelTaskManager.listRecentActiveTasks(any(), anyInt())).thenReturn(List.of());
        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_wb_chat_no_tasks")
                .messageId("om_wbc2")
                .externalChatId("oc_dm1")
                .externalUserId("ou_alice")
                .textContent("今天天气真好")
                .build());

        ArgumentCaptor<InternalSubmitTurnParam> plainCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(plainCaptor.capture());
        assertNull(plainCaptor.getValue().getPromptPrefix());
        verifyNoInteractions(cacheService);
    }

    @Test
    void tasksCommandExplicitSeqPublishAndClarify120sJvmFollowUpContinuation() {
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(18L);
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(dmIdentity);

        ChannelConversationBindingPO binding = new ChannelConversationBindingPO();
        binding.setId(21L);
        binding.setTrunkConversationId(500L);
        when(channelBindingManager.findChatBinding(any())).thenReturn(binding);
        ConversationDTO trunkConv = dmConv(500L, 18L, AgentModeEnum.CHAT);
        when(conversationService.findOwnedConversation(18L, 500L)).thenReturn(trunkConv);

        ChannelTaskPO t1 = taskPo(1, AgentModeEnum.PPT, 601L, "咖啡品牌发布会", ChannelTaskStatusEnum.READY, 10L);
        ChannelTaskPO t2 = taskPo(2, AgentModeEnum.TASK, 602L, "咖啡品鉴报名页", ChannelTaskStatusEnum.PREVIEW, 11L);
        ChannelTaskPO t3 = taskPo(3, AgentModeEnum.PPT, 603L, "四六级考试指导", ChannelTaskStatusEnum.READY, 12L);
        when(channelTaskManager.listRecentActiveTasks(any(), anyInt())).thenReturn(List.of(t3, t2, t1));

        // 1. /tasks 0ms 返回任务列表卡片
        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_tasks_1")
                .messageId("om_tasks")
                .externalChatId("oc_dm1")
                .externalUserId("ou_alice")
                .textContent("/tasks")
                .build());
        verify(feishuStrategy).sendTextReply(argThat(r ->
                r.getText().contains("#1") && r.getText().contains("#2") && r.getText().contains("#3")));
        verifyNoInteractions(modelFactory, turnService);

        // 2. /publish #2 精准点名发布 #2 并更新 channel_task
        clearInvocations(feishuStrategy);
        ConversationDTO webConv2 = dmConv(602L, 18L, AgentModeEnum.TASK);
        when(conversationService.findOwnedConversation(18L, 602L)).thenReturn(webConv2);
        SiteDTO site2 = new SiteDTO();
        site2.setId(92L);
        site2.setUserId(18L);
        site2.setPreviewVersion(1);
        when(siteService.findByConversationId(602L)).thenReturn(site2);
        when(publishService.publish(new SiteVersionParam(18L, 92L, null)))
                .thenReturn(new PublishResultVO(92L, 1, "/sites/18/92/"));

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_pub_seq2")
                .messageId("om_pub2")
                .externalChatId("oc_dm1")
                .externalUserId("ou_alice")
                .textContent("/publish #2")
                .build());

        verify(feishuStrategy).sendTextReply(argThat(r ->
                r.getText().contains("https://www.epsilon.beauty/sites/18/92/") && r.getText().contains("#2")));
        verify(channelTaskManager).updateTaskProgress(argThat(u ->
                Long.valueOf(t2.getId()).equals(u.getTaskId())
                        && ChannelTaskStatusEnum.PUBLISHED.getCode().equals(u.getStatus())
                        && "https://www.epsilon.beauty/sites/18/92/".equals(u.getPublicUrl())));

        // 3. CLARIFY 120s JVM 缓存歧义反问与下一条 "#1" 自动续接原请求（零 Redis 读写）
        clearInvocations(feishuStrategy, channelRouter, turnService);
        doReturn(ChannelRouteDecision.clarify(List.of(1, 3), "请问你想修改哪一份 PPT？", ChannelRouteActionEnum.CONTINUE_TASK))
                .when(channelRouter).route(argThat(p -> "把刚才那份 PPT 换成深蓝科技主题".equals(p.getRawText()) && p.isAllowLlmRouter()));

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_clarify_ask")
                .messageId("om_cl1")
                .externalChatId("oc_dm1")
                .externalUserId("ou_alice")
                .textContent("把刚才那份 PPT 换成深蓝科技主题")
                .build());

        verify(feishuStrategy).sendTextReply(argThat(r ->
                r.getText().contains("请问你想修改哪一份 PPT") && r.getText().contains("#1") && r.getText().contains("#3")));
        verifyNoInteractions(turnService, cacheService);

        // 用户在 120s 内回复 "#1" → 自动从 JVM 缓存取出原请求并执行 CONTINUE_TASK(1)（不再调 Router！）
        clearInvocations(feishuStrategy, channelRouter);
        ConversationDTO pptConv1 = dmConv(601L, 18L, AgentModeEnum.PPT);
        when(conversationService.findOwnedConversation(18L, 601L)).thenReturn(pptConv1);

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_clarify_ans")
                .messageId("om_cl2")
                .externalChatId("oc_dm1")
                .externalUserId("ou_alice")
                .textContent("#1")
                .build());

        verify(channelRouter, never()).route(any());
        ArgumentCaptor<InternalSubmitTurnParam> followTurnCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(followTurnCaptor.capture());
        assertEquals(601L, followTurnCaptor.getValue().getConversationId());
        assertEquals("把刚才那份 PPT 换成深蓝科技主题", followTurnCaptor.getValue().getContent());

        // 再次触发 CLARIFY 后用纯数字 "3" 回复 → 同样直接续接 #3
        clearInvocations(feishuStrategy, channelRouter, turnService);
        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_clarify_ask_2")
                .messageId("om_cl2b")
                .externalChatId("oc_dm1")
                .externalUserId("ou_alice")
                .textContent("把刚才那份 PPT 换成深蓝科技主题")
                .build());

        clearInvocations(feishuStrategy, channelRouter, turnService);
        ConversationDTO pptConv3 = dmConv(603L, 18L, AgentModeEnum.PPT);
        when(conversationService.findOwnedConversation(18L, 603L)).thenReturn(pptConv3);

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_clarify_ans_bare")
                .messageId("om_cl3")
                .externalChatId("oc_dm1")
                .externalUserId("ou_alice")
                .textContent("3")
                .build());

        verify(channelRouter, never()).route(any());
        verify(turnService).submitInternalTurn(argThat(p ->
                Long.valueOf(603L).equals(p.getConversationId())
                        && "把刚才那份 PPT 换成深蓝科技主题".equals(p.getContent())));

        // 4. "#2 发布" 0ms 直接走 PUBLISH_WEB_APP 而不触发耗时重建
        clearInvocations(feishuStrategy, publishService, turnService);
        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_hash_pub_2")
                .messageId("om_hp2")
                .externalChatId("oc_dm1")
                .externalUserId("ou_alice")
                .textContent("#2 发布")
                .build());
        verify(publishService).publish(new SiteVersionParam(18L, 92L, null));
        verifyNoInteractions(turnService);

        // 5. CLARIFY 携带 clarifyAction=PUBLISH_WEB_APP 时，回复 "#2" 直接触发发布而非续改
        clearInvocations(feishuStrategy, publishService, turnService, channelRouter);
        ChannelTaskPO t4 = taskPo(4, AgentModeEnum.TASK, 604L, "另一个站点", ChannelTaskStatusEnum.PREVIEW, 13L);
        when(channelTaskManager.listRecentActiveTasks(any(), anyInt())).thenReturn(List.of(t4, t2));
        doReturn(ChannelRouteDecision.clarify(List.of(2, 4), "请问你想发布哪一个网页？", ChannelRouteActionEnum.PUBLISH_WEB_APP))
                .when(channelRouter).route(argThat(p -> "把站弄上去".equals(p.getRawText()) && p.isAllowLlmRouter()));

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_cl_pub_ask")
                .messageId("om_clp1")
                .externalChatId("oc_dm1")
                .externalUserId("ou_alice")
                .textContent("把站弄上去")
                .build());

        clearInvocations(publishService, turnService);
        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_cl_pub_ans")
                .messageId("om_clp2")
                .externalChatId("oc_dm1")
                .externalUserId("ou_alice")
                .textContent("#2")
                .build());
        verify(publishService).publish(new SiteVersionParam(18L, 92L, null));
        verifyNoInteractions(turnService);
    }

    @Test
    void newCommandClearsTrunkAndArchivesWindowTasks() {
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(18L);
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(dmIdentity);

        ChannelConversationBindingPO binding = new ChannelConversationBindingPO();
        binding.setId(22L);
        binding.setTrunkConversationId(500L);
        when(channelBindingManager.findChatBinding(any())).thenReturn(binding);
        when(conversationService.findOwnedConversation(18L, 500L)).thenReturn(dmConv(500L, 18L, AgentModeEnum.CHAT));

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_new_reset")
                .messageId("om_new")
                .externalChatId("oc_dm1")
                .externalUserId("ou_alice")
                .textContent("/new")
                .build());

        verify(channelBindingManager).clearTrunkConversation(22L);
        verify(channelTaskManager).archiveWindowTasks(argThat(w ->
                "feishu".equals(w.getChannelType()) && "ou_alice".equals(w.getExternalChatId())));
        verify(feishuStrategy).sendTextReply(argThat(r -> r.getText().contains("已开启新对话")));
        verifyNoInteractions(turnService);
    }

    @Test
    void firstMessageBranchOnlyUpdatesChannelTaskWithoutLazilyCreatingTrunk() {
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(18L);
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(dmIdentity);
        when(channelBindingManager.findChatBinding(any())).thenReturn(null);

        ConversationDTO pptBranch = dmConv(710L, 18L, AgentModeEnum.PPT);
        when(conversationService.createChannelConversation(argThat(p -> p != null && p.getMode() == AgentModeEnum.PPT)))
                .thenReturn(pptBranch);

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_first_branch_1")
                .messageId("om_fb1")
                .externalChatId("oc_dm_fresh")
                .externalUserId("ou_alice")
                .textContent("/ppt 季度产品规划")
                .build());

        ArgumentCaptor<InternalSubmitTurnParam> turnCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(turnCaptor.capture());

        // 分支大纲完成 → 仅更新 channel_task，不再懒建主干会话或回写主干消息
        PptDeckPO draftDeck = sampleDeck(710L, 80L, PptDeckStatusEnum.OUTLINE_DRAFT, PptStageEnum.OUTLINE);
        when(pptDeckManager.findByConversationId(710L)).thenReturn(draftDeck);
        turnCaptor.getValue().getCompletionCallback().onComplete(new TurnCompletionResult(
                710L, 1001L, AgentModeEnum.PPT, TurnStatusEnum.DONE, null,
                "大纲完成", null, null, 80L, "outline"));

        verify(channelTaskManager).updateTaskProgress(argThat(u ->
                ChannelTaskStatusEnum.OUTLINE_DRAFT.getCode().equals(u.getStatus())));
        verify(channelBindingManager, never()).upsertTrunkBinding(any());
        verify(conversationService, never()).createChannelConversation(
                argThat(p -> p != null && p.getMode() == AgentModeEnum.CHAT));
    }

    @Test
    void bareTaskSeqWithoutActiveClarifyRepliesUsageHintWithoutSubmittingTurn() {
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(18L);
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(dmIdentity);
        when(channelBindingManager.findChatBinding(any())).thenReturn(null);

        ChannelTaskPO webTask = taskPo(2, AgentModeEnum.TASK, 602L, "咖啡品鉴报名页", ChannelTaskStatusEnum.PREVIEW, 0L);
        when(channelTaskManager.listRecentActiveTasks(any(), anyInt())).thenReturn(List.of(webTask));

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_bare_seq")
                .messageId("om_bseq")
                .externalChatId("oc_dm1")
                .externalUserId("ou_alice")
                .textContent("#2")
                .build());

        verify(feishuStrategy).sendTextReply(argThat(r ->
                r.getText().contains("#2") && r.getText().contains("/publish #2")));
        verifyNoInteractions(turnService, modelFactory);
    }

    // ==================== 核心回归用例 ====================

    @Test
    void dmUnboundUserShouldBeGuidedToBindAndNeverInvokeTurnService() {
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(null);

        ChannelInboundMessageDTO inbound = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_dm_1")
                .messageId("om_1")
                .externalChatId("oc_dm_1")
                .externalGroupId("")
                .externalUserId("ou_alice")
                .textContent("你好，帮我查下资料")
                .build();

        ingressService.handleInbound(inbound);

        ArgumentCaptor<ChannelOutboundReplyDTO> replyCaptor = ArgumentCaptor.forClass(ChannelOutboundReplyDTO.class);
        verify(feishuStrategy).sendTextReply(replyCaptor.capture());
        assertTrue(replyCaptor.getValue().getText().contains("/bind"));
        assertTrue(replyCaptor.getValue().getText().contains("https://www.epsilon.beauty"));
        verifyNoInteractions(turnService, cacheService);
    }

    @Test
    void dmDisabledUserShouldBeRejectedAndNeverInvokeTurnService() {
        ChannelUserIdentityPO disabledIdentity = new ChannelUserIdentityPO();
        disabledIdentity.setUserId(88L);
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(disabledIdentity);
        when(userAccountManager.findActiveUserById(88L))
                .thenThrow(BusinessException.of(ErrorCodeEnum.USER_DISABLED));

        ChannelInboundMessageDTO inbound = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_dm_disabled")
                .messageId("om_disabled")
                .externalChatId("oc_dm_disabled")
                .externalGroupId("")
                .externalUserId("ou_disabled")
                .textContent("/task 绕过封禁建站")
                .build();

        ingressService.handleInbound(inbound);

        verify(feishuStrategy).sendTextReply(argThat(r -> r.getText().contains("已停用")));
        verifyNoInteractions(turnService, conversationService);
    }

    @Test
    void groupDisabledBoundUserShouldBeDeniedPptAccess() {
        when(channelBindingManager.findChatBinding(any())).thenReturn(null);
        ChannelUserIdentityPO disabledBound = new ChannelUserIdentityPO();
        disabledBound.setUserId(89L);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(disabledBound);
        when(userAccountManager.findActiveUserById(89L))
                .thenThrow(BusinessException.of(ErrorCodeEnum.USER_DISABLED));

        ChannelInboundMessageDTO inbound = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_grp_disabled_ppt")
                .messageId("msg_grp_disabled")
                .externalChatId("grp9")
                .externalGroupId("grp9")
                .externalUserId("m_disabled")
                .textContent("/ppt 绕过封禁做PPT")
                .build();

        ingressService.handleInbound(inbound);

        verify(qqStrategy).sendTextReply(argThat(r -> r.getText().contains("已停用")));
        verifyNoInteractions(turnService, conversationService);
    }

    @Test
    void bindCommandShouldConsumeCodeAndReplyWithSwitchedOrBoundStatus() {
        when(channelBindService.bindByCode(any()))
                .thenReturn(new ChannelBindConsumeResultDTO(7L, "Alice", true));

        ChannelInboundMessageDTO inbound = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_bind_1")
                .messageId("msg_b1")
                .externalChatId("u_openid_1")
                .externalGroupId("")
                .externalUserId("u_openid_1")
                .textContent("/bind A7K9P2M4")
                .build();

        ingressService.handleInbound(inbound);

        ArgumentCaptor<ChannelBindByCodeParam> bindCaptor = ArgumentCaptor.forClass(ChannelBindByCodeParam.class);
        verify(channelBindService).bindByCode(bindCaptor.capture());
        assertEquals("A7K9P2M4", bindCaptor.getValue().getCode());
        assertEquals(ChannelIdentityScopeEnum.DM.getCode(), bindCaptor.getValue().getIdentityScope());

        ArgumentCaptor<ChannelOutboundReplyDTO> replyCaptor = ArgumentCaptor.forClass(ChannelOutboundReplyDTO.class);
        verify(qqStrategy).sendTextReply(replyCaptor.capture());
        assertTrue(replyCaptor.getValue().getText().contains("切换绑定"));
        assertTrue(replyCaptor.getValue().getText().contains("Alice"));
        verifyNoInteractions(turnService);
    }

    @Test
    void groupUnboundChatShouldUseGroupBotUserMemoryIsolationAnd3TierSpeakerLabel() {
        when(channelBindingManager.findChatBinding(any())).thenReturn(null);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(null);

        ConversationDTO createdGroupConv = groupConv(501L, AgentModeEnum.CHAT, "group:qq_bot:grp9");
        when(conversationService.createChannelConversation(any())).thenReturn(createdGroupConv);

        ChannelInboundMessageDTO inbound = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_grp_chat_1")
                .messageId("msg_gc1")
                .externalChatId("grp9")
                .externalGroupId("grp9")
                .externalUserId("m_openid_9")
                .externalNickname(null)
                .textContent("帮我们总结一下今天的讨论要点")
                .build();

        ingressService.handleInbound(inbound);

        verifyNoInteractions(modelFactory);
        ArgumentCaptor<CreateChannelConversationParam> convCaptor =
                ArgumentCaptor.forClass(CreateChannelConversationParam.class);
        verify(conversationService).createChannelConversation(convCaptor.capture());
        assertEquals(GROUP_BOT_USER_ID, convCaptor.getValue().getOwnerUserId());
        assertEquals(AgentModeEnum.CHAT, convCaptor.getValue().getMode());
        assertEquals(ChannelChatScopeEnum.GROUP, convCaptor.getValue().getSourceScope());
        assertEquals("group:qq_bot:grp9", convCaptor.getValue().getAgentUserKey());
        verify(channelBindingManager).upsertTrunkBinding(argThat(p -> Long.valueOf(501L).equals(p.getTrunkConversationId())));

        ArgumentCaptor<InternalSubmitTurnParam> turnCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(turnCaptor.capture());
        InternalSubmitTurnParam submitted = turnCaptor.getValue();
        assertEquals(GROUP_BOT_USER_ID, submitted.getUserId());
        assertEquals("帮我们总结一下今天的讨论要点", submitted.getContent());
        assertNotNull(submitted.getPromptPrefix());
        assertTrue(submitted.getPromptPrefix().startsWith("[发言人: 群友#"));
        assertTrue(submitted.getPromptPrefix().endsWith("] "));
        assertNotNull(submitted.getSenderLabel());
        assertTrue(submitted.getSenderLabel().startsWith("群友#"));

        verify(qqStrategy, never()).sendTextReply(any());

        submitted.getCompletionCallback().onComplete(new TurnCompletionResult(
                501L, 1001L, AgentModeEnum.CHAT, TurnStatusEnum.DONE, null,
                "今天讨论了三个核心要点。", null, null, null, null));
        ArgumentCaptor<ChannelOutboundReplyDTO> replyCaptor = ArgumentCaptor.forClass(ChannelOutboundReplyDTO.class);
        verify(qqStrategy).sendTextReply(replyCaptor.capture());
        assertEquals("今天讨论了三个核心要点。", replyCaptor.getValue().getText());
    }

    @Test
    void groupPptPermissionGateOutlineAndReadyDeliveryWithoutWorkbenchLink() {
        // 1. 未绑定用户发 /ppt → 拦截提示先 /bind
        when(channelBindingManager.findChatBinding(any())).thenReturn(null);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(null);

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_gp_1")
                .messageId("msg_gp1")
                .externalChatId("grp9")
                .externalGroupId("grp9")
                .externalUserId("m_unbound")
                .textContent("/ppt 季度复盘")
                .build());
        verify(qqStrategy).sendTextReply(argThat(r -> r.getText().contains("/bind")));
        verifyNoInteractions(turnService);

        // 2. 未绑定用户在存在唯一 OUTLINE_DRAFT 任务时喊「确认」→ 拦截提示先 /bind
        ChannelTaskPO draftTask = taskPo(1, AgentModeEnum.PPT, 601L, "季度复盘", ChannelTaskStatusEnum.OUTLINE_DRAFT, 0L);
        when(channelTaskManager.listRecentActiveTasks(any(), anyInt())).thenReturn(List.of(draftTask));

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_gp_2")
                .messageId("msg_gp2")
                .externalChatId("grp9")
                .externalGroupId("grp9")
                .externalUserId("m_unbound")
                .textContent("确认")
                .build());
        verify(qqStrategy, times(2)).sendTextReply(argThat(r -> r.getText().contains("/bind")));
        verifyNoInteractions(turnService);

        // 3. 已绑定用户发 /ppt → 创建群 PPT 分支会话、秒回占位 ACK、大纲回调与 READY 回调不含 /c/{convId}
        clearInvocations(qqStrategy);
        when(channelTaskManager.listRecentActiveTasks(any(), anyInt())).thenReturn(List.of());
        ChannelUserIdentityPO boundId = new ChannelUserIdentityPO();
        boundId.setUserId(42L);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(boundId);
        UserPO alice = new UserPO();
        alice.setId(42L);
        alice.setNickname("产品Alice");
        when(userAccountManager.findActiveUserById(42L)).thenReturn(alice);
        ConversationDTO pptConv = groupConv(601L, AgentModeEnum.PPT, "group:qq_bot:grp9");
        when(conversationService.createChannelConversation(any())).thenReturn(pptConv);
        PptDeckPO draftDeck = sampleDeck(601L, 77L, PptDeckStatusEnum.OUTLINE_DRAFT, PptStageEnum.OUTLINE);
        when(pptDeckManager.findByConversationId(601L)).thenReturn(draftDeck);

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_gp_3")
                .messageId("msg_gp3")
                .externalChatId("grp9")
                .externalGroupId("grp9")
                .externalUserId("m_alice")
                .textContent("/ppt 季度复盘")
                .build());

        ArgumentCaptor<InternalSubmitTurnParam> turnCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(turnCaptor.capture());
        assertEquals("[发言人: 产品Alice] ", turnCaptor.getValue().getPromptPrefix());
        verify(qqStrategy, times(1)).sendTextReply(argThat(r -> r.getText().contains("已收到")));

        TurnCompletionCallback callback = turnCaptor.getValue().getCompletionCallback();
        callback.onComplete(new TurnCompletionResult(
                601L, 1001L, AgentModeEnum.PPT, TurnStatusEnum.DONE, null,
                "我已为你生成大纲", null, null, 77L, "outline"));
        verify(qqStrategy).sendTextReply(argThat(r ->
                r.getText().contains("1. 封面：年度复盘") && r.getText().contains("确认")));

        callback.onComplete(new TurnCompletionResult(
                601L, 1002L, AgentModeEnum.PPT, TurnStatusEnum.DONE, null,
                "PPT 已渲染完成", null, null, 77L, "ready"));

        ArgumentCaptor<ChannelFileReplyParam> fileCaptor = ArgumentCaptor.forClass(ChannelFileReplyParam.class);
        verify(qqStrategy).sendFileReply(fileCaptor.capture());
        assertEquals("年度复盘.pptx", fileCaptor.getValue().getFilename());
        String signedUrl = fileCaptor.getValue().getPublicSignedUrl();
        assertTrue(signedUrl.contains("/api/artifacts/77/public-download/") && signedUrl.endsWith("/ppt-77.pptx"));
        assertFalse(signedUrl.contains("?"));
        assertFalse(signedUrl.contains("%"));
        assertNull(fileCaptor.getValue().getFileBytes());

        ArgumentCaptor<ChannelOutboundReplyDTO> allTextReplies = ArgumentCaptor.forClass(ChannelOutboundReplyDTO.class);
        verify(qqStrategy, times(3)).sendTextReply(allTextReplies.capture());
        String readyText = allTextReplies.getAllValues().get(2).getText();
        assertTrue(readyText.contains("《年度复盘》"));
        assertTrue(readyText.contains("/api/artifacts/77/public-download/") && readyText.contains("/ppt-77.pptx"));
        assertFalse(readyText.contains("/c/601"), "群聊 PPT 绝不可下发会 403 的 /c/{convId} 链接");
        verifyNoInteractions(artifactService);
    }

    @Test
    void groupTaskRequiresBindingAndSupportsBuildPublishAndDmWebPublish() {
        // 1. 群聊未绑定用户发 /task → 拦截提示先 /bind
        when(channelBindingManager.findChatBinding(any())).thenReturn(null);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(null);
        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_gw_unbound")
                .messageId("om_gw0")
                .externalChatId("oc_grp1")
                .externalGroupId("oc_grp1")
                .externalUserId("ou_guest")
                .textContent("/task 做一个咖啡店官网")
                .build());
        verify(feishuStrategy).sendTextReply(argThat(r -> r.getText().contains("/bind")));
        verifyNoInteractions(turnService);

        // 2. 群聊已绑定成员发 /task → 在 groupBotUserId 下构建分支，终态引导 /publish 且不下发 /c/{convId}
        clearInvocations(feishuStrategy);
        ChannelUserIdentityPO grpBound = new ChannelUserIdentityPO();
        grpBound.setUserId(18L);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(grpBound);

        ConversationDTO grpWebConv = groupConv(807L, AgentModeEnum.TASK, "group:feishu:oc_grp1");
        when(conversationService.createChannelConversation(any())).thenReturn(grpWebConv);

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_gw_bound")
                .messageId("om_gw1")
                .externalChatId("oc_grp1")
                .externalGroupId("oc_grp1")
                .externalUserId("ou_alice")
                .textContent("/task 做一个咖啡店官网")
                .build());

        verify(cacheService).hIncrement(
                matches("^channel:group:limit:\\d{10}:feishu:oc_grp1$"), eq("task"), eq(1L), eq(Duration.ofHours(2)));
        ArgumentCaptor<InternalSubmitTurnParam> grpTurnCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(grpTurnCaptor.capture());
        assertEquals(GROUP_BOT_USER_ID, grpTurnCaptor.getValue().getUserId());
        verify(feishuStrategy).sendTextReply(argThat(r -> r.getText().contains("已收到")));

        grpTurnCaptor.getValue().getCompletionCallback().onComplete(new TurnCompletionResult(
                807L, 1001L, AgentModeEnum.TASK, TurnStatusEnum.DONE, null,
                "已为你构建极简风格咖啡店官网。", 77L, 1, null, null));

        ArgumentCaptor<ChannelOutboundReplyDTO> grpReplies = ArgumentCaptor.forClass(ChannelOutboundReplyDTO.class);
        verify(feishuStrategy, times(2)).sendTextReply(grpReplies.capture());
        String grpDoneReply = grpReplies.getAllValues().get(1).getText();
        assertTrue(grpDoneReply.contains("/publish"));
        assertFalse(grpDoneReply.contains("/c/807"), "群聊建站不应下发会 403 的 /c/{convId}");

        // 3. 群聊已绑定成员发 /publish → 查任务账本中最新的可发布 TASK 任务并发布
        clearInvocations(feishuStrategy);
        ChannelTaskPO grpWebTask = taskPo(1, AgentModeEnum.TASK, 807L, "做一个咖啡店官网", ChannelTaskStatusEnum.PREVIEW, 0L);
        when(channelTaskManager.listRecentActiveTasks(any(), anyInt())).thenReturn(List.of(grpWebTask));
        when(conversationService.findOwnedConversation(GROUP_BOT_USER_ID, 807L)).thenReturn(grpWebConv);
        SiteDTO grpSite = new SiteDTO();
        grpSite.setId(77L);
        grpSite.setUserId(GROUP_BOT_USER_ID);
        grpSite.setPreviewVersion(1);
        when(siteService.findByConversationId(807L)).thenReturn(grpSite);
        when(publishService.publish(new SiteVersionParam(GROUP_BOT_USER_ID, 77L, null)))
                .thenReturn(new PublishResultVO(77L, 1, "/sites/900/77/"));

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_gw_pub")
                .messageId("om_gw2")
                .externalChatId("oc_grp1")
                .externalGroupId("oc_grp1")
                .externalUserId("ou_alice")
                .textContent("/publish")
                .build());

        verify(feishuStrategy).sendTextReply(argThat(r ->
                r.getText().contains("https://www.epsilon.beauty/sites/900/77/")
                        && !r.getText().contains("/c/807")));

        // 4. DM 已绑定用户 /task 构建 + /publish #1 → 下发公开链接与 /c/808 工作台链接
        clearInvocations(feishuStrategy, turnService);
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(18L);
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(dmIdentity);
        when(channelBindingManager.findChatBinding(any())).thenReturn(null);
        when(channelTaskManager.listRecentActiveTasks(any(), anyInt())).thenReturn(List.of());

        ConversationDTO dmWebConv = dmConv(808L, 18L, AgentModeEnum.TASK);
        when(conversationService.createChannelConversation(any())).thenReturn(dmWebConv);

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_dw_1")
                .messageId("om_dw1")
                .externalChatId("oc_dm1")
                .externalGroupId("")
                .externalUserId("ou_alice")
                .textContent("/task 做一个咖啡店官网")
                .build());

        ArgumentCaptor<InternalSubmitTurnParam> turnCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(turnCaptor.capture());
        verify(feishuStrategy).sendTextReply(argThat(r -> r.getText().contains("已收到")));

        turnCaptor.getValue().getCompletionCallback().onComplete(new TurnCompletionResult(
                808L, 1001L, AgentModeEnum.TASK, TurnStatusEnum.DONE, null,
                "已为你构建极简风格咖啡店官网。", 99L, 1, null, null));

        ArgumentCaptor<ChannelOutboundReplyDTO> replies = ArgumentCaptor.forClass(ChannelOutboundReplyDTO.class);
        verify(feishuStrategy, times(2)).sendTextReply(replies.capture());
        String finalReply = replies.getAllValues().get(1).getText();
        assertTrue(finalReply.contains("https://www.epsilon.beauty/c/808"));
        assertTrue(finalReply.contains("v1"));
        assertTrue(finalReply.contains("/publish"));

        clearInvocations(feishuStrategy);
        ChannelTaskPO dmWebTask = taskPo(1, AgentModeEnum.TASK, 808L, "做一个咖啡店官网", ChannelTaskStatusEnum.PREVIEW, 0L);
        when(channelTaskManager.listRecentActiveTasks(any(), anyInt())).thenReturn(List.of(dmWebTask));
        when(conversationService.findOwnedConversation(18L, 808L)).thenReturn(dmWebConv);
        SiteDTO dmSite = new SiteDTO();
        dmSite.setId(99L);
        dmSite.setUserId(18L);
        dmSite.setPreviewVersion(1);
        when(siteService.findByConversationId(808L)).thenReturn(dmSite);
        when(publishService.publish(new SiteVersionParam(18L, 99L, null)))
                .thenReturn(new PublishResultVO(99L, 1, "/sites/18/99/"));

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_dw_pub")
                .messageId("om_dw2")
                .externalChatId("oc_dm1")
                .externalGroupId("")
                .externalUserId("ou_alice")
                .textContent("/publish #1")
                .build());

        verify(feishuStrategy).sendTextReply(argThat(r ->
                r.getText().contains("https://www.epsilon.beauty/sites/18/99/")
                        && r.getText().contains("https://www.epsilon.beauty/c/808")));
    }

    @Test
    void dmFeishuPptReadyReadsAndClosesStreamSendsFileAndWorkbenchLink() {
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(18L);
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(dmIdentity);
        when(channelBindingManager.findChatBinding(any())).thenReturn(null);

        ConversationDTO dmPptConv = dmConv(809L, 18L, AgentModeEnum.PPT);
        when(conversationService.createChannelConversation(any())).thenReturn(dmPptConv);

        AtomicBoolean streamClosed = new AtomicBoolean(false);
        ByteArrayInputStream trackedStream = new ByteArrayInputStream("PK-PPTX-DATA".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public void close() throws IOException {
                streamClosed.set(true);
                super.close();
            }
        };
        when(artifactService.openPublicSignedDownload(88L))
                .thenReturn(new ArtifactDownloadDTO(88L, "季度复盘.pptx", PptDeckManager.PPTX_CONTENT_TYPE, 12L, trackedStream));

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_dp_1")
                .messageId("om_dp1")
                .externalChatId("oc_dm1")
                .externalGroupId("")
                .externalUserId("ou_alice")
                .textContent("/ppt 季度复盘")
                .build());

        ArgumentCaptor<InternalSubmitTurnParam> turnCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(turnCaptor.capture());

        turnCaptor.getValue().getCompletionCallback().onComplete(new TurnCompletionResult(
                809L, 1001L, AgentModeEnum.PPT, TurnStatusEnum.DONE, null,
                "PPT 已就绪", null, null, 88L, "ready"));

        assertTrue(streamClosed.get(), "读取 PPT 产物字节流后必须通过 try-with-resources 关闭流");
        ArgumentCaptor<ChannelFileReplyParam> fileCaptor = ArgumentCaptor.forClass(ChannelFileReplyParam.class);
        verify(feishuStrategy).sendFileReply(fileCaptor.capture());
        assertEquals("季度复盘.pptx", fileCaptor.getValue().getFilename());
        assertArrayEquals("PK-PPTX-DATA".getBytes(StandardCharsets.UTF_8), fileCaptor.getValue().getFileBytes());

        ArgumentCaptor<ChannelOutboundReplyDTO> replies = ArgumentCaptor.forClass(ChannelOutboundReplyDTO.class);
        verify(feishuStrategy, times(2)).sendTextReply(replies.capture());
        String readyReply = replies.getAllValues().get(1).getText();
        assertTrue(readyReply.contains("《季度复盘》"));
        assertTrue(readyReply.contains("/api/artifacts/88/public-download/") && readyReply.contains("/ppt-88.pptx"));
        assertFalse(readyReply.contains("%"));
        assertFalse(readyReply.contains("?exp="));
        assertTrue(readyReply.contains("https://www.epsilon.beauty/c/809"));
    }

    @Test
    void softDeletedTrunkPointerSelfHealsAndCreatesFreshTrunkConversation() {
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(18L);
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(dmIdentity);

        ChannelConversationBindingPO staleBinding = new ChannelConversationBindingPO();
        staleBinding.setId(55L);
        staleBinding.setTrunkConversationId(404L);
        when(channelBindingManager.findChatBinding(any())).thenReturn(staleBinding);
        when(conversationService.findOwnedConversation(18L, 404L))
                .thenThrow(BusinessException.notFound("会话不存在：404"));

        ConversationDTO freshConv = dmConv(909L, 18L, AgentModeEnum.CHAT);
        when(conversationService.createChannelConversation(any())).thenReturn(freshConv);

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_heal_1")
                .messageId("om_h1")
                .externalChatId("oc_dm1")
                .externalGroupId("")
                .externalUserId("ou_alice")
                .textContent("继续聊刚才的话题")
                .build());

        verify(channelBindingManager).clearTrunkConversation(55L);
        verify(conversationService).createChannelConversation(any());
        verify(channelBindingManager).upsertTrunkBinding(argThat(p -> Long.valueOf(909L).equals(p.getTrunkConversationId())));
        verify(turnService).submitInternalTurn(argThat(p -> Long.valueOf(909L).equals(p.getConversationId())));
    }

    @Test
    void duplicateEventIgnoredByJvmGuardActiveConflictHandledAndBlocksExtractionAndTitleSanitized() {
        // 1. 同一 eventId 重复投递 → 首次处理，第二次被 JVM ExpiringCache 直接丢弃
        ChannelInboundMessageDTO dupMsg = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_dup")
                .externalUserId("ou_1")
                .textContent("/help")
                .build();
        ingressService.handleInbound(dupMsg);
        verify(feishuStrategy, times(1)).sendTextReply(any());

        clearInvocations(feishuStrategy);
        ingressService.handleInbound(dupMsg);
        verify(feishuStrategy, never()).sendTextReply(any());
        verify(feishuStrategy, never()).sendFileReply(any());
        verifyNoInteractions(turnService);

        // 2. TURN_ACTIVE_CONFLICT 礼貌提示忙碌
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(18L);
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(dmIdentity);
        when(channelBindingManager.findChatBinding(any())).thenReturn(null);
        ConversationDTO conv = dmConv(910L, 18L, AgentModeEnum.CHAT);
        when(conversationService.createChannelConversation(any())).thenReturn(conv);
        when(turnService.submitInternalTurn(any())).thenThrow(BusinessException.of(ErrorCodeEnum.TURN_ACTIVE_CONFLICT));

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_conflict")
                .messageId("om_c1")
                .externalChatId("oc_dm1")
                .externalUserId("ou_1")
                .textContent("连发消息")
                .build());
        verify(feishuStrategy).sendTextReply(argThat(r -> r.getText().contains("仍在处理中")));

        // 3. TurnServiceImpl.extractCompletionResult 精准区分 outline / ready / 纯文字追问 / web_app ready
        TurnCompletionResult textOnly = TurnServiceImpl.extractCompletionResult(
                1L, 2L, AgentModeEnum.PPT, TurnStatusEnum.DONE, null,
                List.of(Map.of("type", "text", "source", "main", "text", "我使用的是 editorial 主题。")));
        assertEquals("我使用的是 editorial 主题。", textOnly.assistantText());
        assertNull(textOnly.pptArtifactIdInTurn());
        assertNull(textOnly.pptStageInTurn());

        TurnCompletionResult outlineRes = TurnServiceImpl.extractCompletionResult(
                1L, 3L, AgentModeEnum.PPT, TurnStatusEnum.DONE, null,
                List.of(Map.of(
                        "type", "artifact",
                        "artifactId", 77L,
                        "kind", "ppt",
                        "status", "generating",
                        "meta", Map.of("stage", "outline"))));
        assertEquals(77L, outlineRes.pptArtifactIdInTurn());
        assertEquals("outline", outlineRes.pptStageInTurn());

        TurnCompletionResult readyRes = TurnServiceImpl.extractCompletionResult(
                1L, 4L, AgentModeEnum.PPT, TurnStatusEnum.DONE, null,
                List.of(Map.of(
                        "type", "artifact",
                        "artifactId", 77L,
                        "kind", "ppt",
                        "status", "ready",
                        "meta", Map.of("stage", "ready"))));
        assertEquals(77L, readyRes.pptArtifactIdInTurn());
        assertEquals("ready", readyRes.pptStageInTurn());

        TurnCompletionResult webRes = TurnServiceImpl.extractCompletionResult(
                1L, 5L, AgentModeEnum.TASK, TurnStatusEnum.DONE, null,
                List.of(Map.of(
                        "type", "artifact",
                        "artifactId", 99L,
                        "kind", "web_app",
                        "status", "ready",
                        "siteId", 55L,
                        "version", 2,
                        "meta", Map.of("siteId", 55L))));
        assertEquals(55L, webRes.builtSiteIdInTurn());
        assertEquals(2, webRes.builtSiteVersionInTurn());

        TurnCompletionResult fileRes = TurnServiceImpl.extractCompletionResult(
                1L, 6L, AgentModeEnum.TASK, TurnStatusEnum.DONE, null,
                List.of(Map.of(
                        "type", "artifact",
                        "artifactId", 188L,
                        "kind", "workspace_file",
                        "status", "ready",
                        "title", "chart.png",
                        "meta", Map.of("filename", "chart.png", "contentType", "image/png", "sizeBytes", 2048L))));
        assertEquals(1, fileRes.publishedWorkspaceFilesInTurn().size());
        assertEquals(188L, fileRes.publishedWorkspaceFilesInTurn().get(0).artifactId());
        assertEquals("chart.png", fileRes.publishedWorkspaceFilesInTurn().get(0).filename());

        // 4. TurnPersistenceManager 自动标题不被 [发言人: ...] 前缀污染
        assertEquals("帮我做一份季度复盘",
                TurnPersistenceManager.resolveUpdatedTitle(
                        ChatConstant.DEFAULT_CONVERSATION_TITLE, "[发言人: 群友#a3f9] 帮我做一份季度复盘"));
    }

    @Test
    void submitInternalTurnPassesPromptPrefixSenderBlockAndSwallowsCallbackExceptions() {
        com.mcc.webagent.agent.mode.AgentModeRegistry modeRegistry = mock(com.mcc.webagent.agent.mode.AgentModeRegistry.class);
        com.mcc.webagent.agent.mode.AgentModeHandler chatHandler = mock(com.mcc.webagent.agent.mode.AgentModeHandler.class);
        com.mcc.webagent.agent.model.ModelFactory modelFactory = mock(com.mcc.webagent.agent.model.ModelFactory.class);
        com.mcc.webagent.service.TurnEventService turnEventService = mock(com.mcc.webagent.service.TurnEventService.class);
        TurnPersistenceManager persistenceManager = mock(TurnPersistenceManager.class);
        AgentStateManager localAgentStateManager = mock(AgentStateManager.class);
        java.util.concurrent.ExecutorService directExecutor = mock(java.util.concurrent.ExecutorService.class);

        when(modeRegistry.requireHandler(AgentModeEnum.CHAT)).thenReturn(chatHandler);
        when(modelFactory.resolveOptional(any())).thenReturn(Optional.of(
                new com.mcc.webagent.agent.model.ModelFactory.ResolvedModel(
                        com.mcc.webagent.common.enums.ModelSlotEnum.CHAT, "chat", "qwen-plus", null)));

        ConversationDTO conv = groupConv(999L, AgentModeEnum.CHAT, "group:feishu:oc_1");
        when(conversationService.findOwnedConversation(GROUP_BOT_USER_ID, 999L)).thenReturn(conv);
        when(localAgentStateManager.getContextSize("group:feishu:oc_1", "chat-999")).thenReturn(0);

        com.mcc.webagent.model.po.ChatTurnPO turnPO = new com.mcc.webagent.model.po.ChatTurnPO();
        turnPO.setId(5001L);
        turnPO.setConversationId(999L);
        turnPO.setUserId(GROUP_BOT_USER_ID);
        when(persistenceManager.insertRunningTurn(eq(999L), eq(GROUP_BOT_USER_ID), eq(AgentModeEnum.CHAT), eq("qwen-plus"), eq(0)))
                .thenReturn(turnPO);
        when(persistenceManager.buildSenderBlock("张三", "feishu"))
                .thenReturn(Map.of("type", "sender", "label", "张三", "channel", "feishu"));
        when(persistenceManager.insertAssistantMessage(eq(999L), eq(5001L), anyList(), anyString(), any()))
                .thenReturn(6001L);
        when(turnEventService.publish(eq(5001L), any(), any())).thenReturn(1);

        doAnswer(inv -> {
            com.mcc.webagent.agent.context.TurnExecutionContext ctx = inv.getArgument(0);
            assertEquals("[发言人: 张三] ", ctx.promptPrefix());
            assertEquals("[发言人: 张三] 群聊问题", ctx.buildPrefixedUserContent());
            assertTrue(ctx.disableLongTermMemory());
            assertEquals("group:feishu:oc_1", ctx.resolveAgentUserKey());
            ctx.eventMapper().emitTextDelta("main", "这是回答");
            return null;
        }).when(chatHandler).execute(any(), any());
        doAnswer(inv -> {
            ((Runnable) inv.getArgument(0)).run();
            return null;
        }).when(directExecutor).submit(any(Runnable.class));

        TurnServiceImpl realTurnService = new TurnServiceImpl(
                properties,
                conversationService,
                mock(com.mcc.webagent.service.SiteService.class),
                modeRegistry,
                mock(com.mcc.webagent.agent.mode.HarnessAgentExecutor.class),
                modelFactory,
                turnEventService,
                persistenceManager,
                localAgentStateManager,
                mock(com.mcc.webagent.service.VisualSelectionService.class),
                directExecutor);

        AtomicBoolean callbackInvoked = new AtomicBoolean(false);
        SubmitTurnVO vo = realTurnService.submitInternalTurn(InternalSubmitTurnParam.builder()
                .userId(GROUP_BOT_USER_ID)
                .conversationId(999L)
                .content("群聊问题")
                .promptPrefix("[发言人: 张三] ")
                .senderLabel("张三")
                .senderChannel("feishu")
                .completionCallback(result -> {
                    callbackInvoked.set(true);
                    assertEquals(TurnStatusEnum.DONE, result.finalStatus());
                    assertEquals("这是回答", result.assistantText());
                    throw new RuntimeException("模拟外部 IM 网络抖动异常");
                })
                .build());

        assertEquals(5001L, vo.getTurnId());
        assertTrue(callbackInvoked.get());
        verify(persistenceManager).insertUserMessage(eq(conv), eq(5001L), eq("群聊问题"),
                Mockito.<List<Map<String, Object>>>argThat(
                        blocks -> blocks.size() == 1 && "sender".equals(blocks.get(0).get("type"))));
        verify(turnEventService).completeTurn(5001L);
    }

    private static ConversationDTO groupConv(Long id, AgentModeEnum mode, String agentUserKey) {
        ConversationDTO dto = new ConversationDTO();
        dto.setId(id);
        dto.setUserId(GROUP_BOT_USER_ID);
        dto.setMode(mode.getCode());
        dto.setSessionId("chat-" + id);
        dto.setSourceChannel(ChannelTypeEnum.QQ_BOT.getCode());
        dto.setSourceScope(ChannelChatScopeEnum.GROUP.getCode());
        dto.setAgentUserKey(agentUserKey);
        return dto;
    }

    private static ConversationDTO dmConv(Long id, Long userId, AgentModeEnum mode) {
        ConversationDTO dto = new ConversationDTO();
        dto.setId(id);
        dto.setUserId(userId);
        dto.setMode(mode.getCode());
        dto.setSessionId("chat-" + id);
        dto.setSourceChannel(ChannelTypeEnum.FEISHU.getCode());
        dto.setSourceScope(ChannelChatScopeEnum.DM.getCode());
        return dto;
    }

    private static ChannelTaskPO taskPo(
            int seq,
            AgentModeEnum mode,
            Long convId,
            String title,
            ChannelTaskStatusEnum status,
            Long lastTrunkMsgId) {
        ChannelTaskPO po = new ChannelTaskPO();
        po.setId(seq * 100L);
        po.setTaskSeq(seq);
        po.setMode(mode.getCode());
        po.setConversationId(convId);
        po.setTitle(title);
        po.setStatus(status.getCode());
        po.setLastTrunkMsgId(lastTrunkMsgId);
        po.setArchived(Boolean.FALSE);
        po.setUpdatedAt(OffsetDateTime.now());
        return po;
    }

    private static ChatMessagePO userMsgWithSender(Long id, String senderLabel, String text) {
        ChatMessagePO msg = new ChatMessagePO();
        msg.setId(id);
        msg.setRole(MessageRoleEnum.USER.getCode());
        msg.setBlocks(List.of(
                Map.of("type", "sender", "label", senderLabel, "channel", "qq_bot"),
                Map.of("type", "text", "source", "main", "text", text)));
        msg.setTextPreview(text);
        return msg;
    }

    private static ChatMessagePO assistantMsg(Long id, String text) {
        ChatMessagePO msg = new ChatMessagePO();
        msg.setId(id);
        msg.setRole(MessageRoleEnum.ASSISTANT.getCode());
        msg.setBlocks(List.of(Map.of("type", "text", "source", "main", "text", text)));
        msg.setTextPreview(text);
        return msg;
    }

    private static PptDeckPO sampleDeck(Long convId, Long artifactId, PptDeckStatusEnum status, PptStageEnum stage) {
        PptOutlineDTO.SlideOutlineItem s1 = new PptOutlineDTO.SlideOutlineItem();
        s1.setPageIndex(1);
        s1.setTitle("封面：年度复盘");
        s1.setKeyPoints(List.of("核心增长 120%"));

        PptOutlineDTO outline = new PptOutlineDTO();
        outline.setTitle("年度复盘");
        outline.setSlides(List.of(s1));

        PptDeckPO deck = new PptDeckPO();
        deck.setId(10L);
        deck.setConversationId(convId);
        deck.setArtifactId(artifactId);
        deck.setTitle("年度复盘");
        deck.setStatus(status.getCode());
        deck.setStage(stage.getCode());
        deck.setOutlineJson(outline);
        return deck;
    }

    @Test
    void stopCommandAndPptLiveProgressEnrichment() {
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(18L);
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(dmIdentity);
        when(channelBindingManager.findChatBinding(any())).thenReturn(null);

        // 1. 关键阶段进度：PPT 任务处于 IMAGES 阶段展示「配图生成中」，WEB_APP 任务沿用 latest_summary
        ChannelTaskPO runningPpt = taskPo(1, AgentModeEnum.PPT, 801L, "春季发布会", ChannelTaskStatusEnum.RUNNING, 0L);
        ChannelTaskPO runningWeb = taskPo(2, AgentModeEnum.TASK, 802L, "咖啡报名页", ChannelTaskStatusEnum.RUNNING, 0L);
        runningWeb.setLatestSummary("正在后台构建网页应用…");
        when(channelTaskManager.listRecentActiveTasks(any(), anyInt())).thenReturn(List.of(runningPpt, runningWeb));

        PptDeckPO imgDeck = sampleDeck(801L, 71L, PptDeckStatusEnum.RUNNING, PptStageEnum.IMAGES);
        when(pptDeckManager.findByConversationId(801L)).thenReturn(imgDeck);

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_dm_tasks_live")
                .messageId("msg_live1")
                .externalChatId("u_alice")
                .externalUserId("u_alice")
                .textContent("/tasks")
                .build());

        ArgumentCaptor<ChannelOutboundReplyDTO> tasksReply = ArgumentCaptor.forClass(ChannelOutboundReplyDTO.class);
        verify(qqStrategy).sendTextReply(tasksReply.capture());
        assertTrue(tasksReply.getValue().getText().contains("配图生成中"));
        assertTrue(tasksReply.getValue().getText().contains("正在后台构建网页应用…"));

        // 2. /stop #1 中断活跃轮次并将任务状态收敛为 STOPPED
        clearInvocations(qqStrategy, channelTaskManager);
        when(turnService.stopActiveTurnByConversation(18L, 801L)).thenReturn(true);
        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_stop_1")
                .messageId("msg_stop1")
                .externalChatId("u_alice")
                .externalUserId("u_alice")
                .textContent("/stop #1")
                .build());

        verify(turnService).stopActiveTurnByConversation(18L, 801L);
        verify(channelTaskManager).updateTaskProgress(argThat(u ->
                Long.valueOf(runningPpt.getId()).equals(u.getTaskId())
                        && ChannelTaskStatusEnum.STOPPED.getCode().equals(u.getStatus())
                        && "已手动停止任务".equals(u.getLatestSummary())));
        verify(qqStrategy).sendTextReply(argThat(r -> r.getText().contains("已停止任务 #1")));

        // 3. 多任务运行中发 /stop → 触发 CLARIFY(STOP_TASK)，回复 "#2" 立即停止 #2（即使活跃轮次已结束也收敛僵死 RUNNING）
        clearInvocations(qqStrategy, channelTaskManager, turnService);
        when(turnService.stopActiveTurnByConversation(18L, 802L)).thenReturn(false);
        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_stop_ambig")
                .messageId("msg_stop_ambig")
                .externalChatId("u_alice")
                .externalUserId("u_alice")
                .textContent("/stop")
                .build());
        verify(qqStrategy).sendTextReply(argThat(r -> r.getText().contains("停止哪一个")));

        clearInvocations(qqStrategy);
        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_stop_clarify_ans")
                .messageId("msg_stop_ans")
                .externalChatId("u_alice")
                .externalUserId("u_alice")
                .textContent("#2")
                .build());
        verify(turnService).stopActiveTurnByConversation(18L, 802L);
        verify(channelTaskManager).updateTaskProgress(argThat(u ->
                Long.valueOf(runningWeb.getId()).equals(u.getTaskId())
                        && ChannelTaskStatusEnum.STOPPED.getCode().equals(u.getStatus())));
        verify(qqStrategy).sendTextReply(argThat(r -> r.getText().contains("收敛为「已停止」")));

        // 4. 未绑定群友发 /stop 被拦截引导 /bind
        clearInvocations(qqStrategy);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(null);
        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_grp_unbound_stop")
                .messageId("msg_gus")
                .externalChatId("grp9")
                .externalGroupId("grp9")
                .externalUserId("m_guest")
                .textContent("/stop #1")
                .build());
        verify(qqStrategy).sendTextReply(argThat(r -> r.getText().contains("/bind")));
    }

    @Test
    void turnServiceStopsActiveTurnByConversation() {
        com.mcc.webagent.agent.mode.AgentModeRegistry modeRegistry = mock(com.mcc.webagent.agent.mode.AgentModeRegistry.class);
        com.mcc.webagent.agent.mode.AgentModeHandler webHandler = mock(com.mcc.webagent.agent.mode.AgentModeHandler.class);
        com.mcc.webagent.agent.model.ModelFactory localModelFactory = mock(com.mcc.webagent.agent.model.ModelFactory.class);
        com.mcc.webagent.service.TurnEventService localTurnEventService = mock(com.mcc.webagent.service.TurnEventService.class);
        TurnPersistenceManager localPersistence = mock(TurnPersistenceManager.class);
        AgentStateManager localAgentState = mock(AgentStateManager.class);
        java.util.concurrent.ExecutorService manualExecutor = mock(java.util.concurrent.ExecutorService.class);

        when(modeRegistry.requireHandler(AgentModeEnum.TASK)).thenReturn(webHandler);
        when(localModelFactory.resolveOptional(any())).thenReturn(Optional.of(
                new com.mcc.webagent.agent.model.ModelFactory.ResolvedModel(
                        com.mcc.webagent.common.enums.ModelSlotEnum.CHAT, "chat", "qwen-plus", null)));

        ConversationDTO conv = dmConv(950L, 18L, AgentModeEnum.TASK);
        when(conversationService.findOwnedConversation(18L, 950L)).thenReturn(conv);
        SiteDTO site = new SiteDTO();
        site.setId(66L);
        when(siteService.findByConversationId(950L)).thenReturn(site);

        ChatTurnPO turnPO = new ChatTurnPO();
        turnPO.setId(6001L);
        turnPO.setConversationId(950L);
        turnPO.setUserId(18L);
        turnPO.setStatus(TurnStatusEnum.RUNNING.getCode());
        when(localPersistence.insertRunningTurn(eq(950L), eq(18L), eq(AgentModeEnum.TASK), anyString(), anyInt()))
                .thenReturn(turnPO);
        when(localPersistence.findOwnedTurnById(18L, 6001L)).thenReturn(turnPO);
        when(localTurnEventService.publish(eq(6001L), any(), any())).thenReturn(1);

        java.util.concurrent.atomic.AtomicReference<Runnable> submittedTask = new java.util.concurrent.atomic.AtomicReference<>();
        doAnswer(inv -> {
            submittedTask.set(inv.getArgument(0));
            return null;
        }).when(manualExecutor).submit(any(Runnable.class));

        java.util.concurrent.atomic.AtomicBoolean handleInterrupted = new java.util.concurrent.atomic.AtomicBoolean(false);

        TurnServiceImpl localTurnService = new TurnServiceImpl(
                properties, conversationService, siteService, modeRegistry,
                mock(com.mcc.webagent.agent.mode.HarnessAgentExecutor.class), localModelFactory,
                localTurnEventService, localPersistence, localAgentState, null, manualExecutor);

        doAnswer(inv -> {
            java.util.function.Consumer<com.mcc.webagent.agent.context.TurnExecutionHandle> onHandle = inv.getArgument(1);
            onHandle.accept(() -> handleInterrupted.set(true));
            assertTrue(localTurnService.stopActiveTurnByConversation(18L, 950L));
            return null;
        }).when(webHandler).execute(any(), any());

        localTurnService.submitInternalTurn(InternalSubmitTurnParam.builder()
                .userId(18L)
                .conversationId(950L)
                .content("做一个博客")
                .build());

        assertNotNull(submittedTask.get());
        submittedTask.get().run();

        assertTrue(handleInterrupted.get(), "stopActiveTurnByConversation 应触发底层句柄中断");
        assertFalse(localTurnService.stopActiveTurnByConversation(18L, 9999L));
    }

    @Test
    void superAgentBranchFeedbackComposesStageWithInstructionRecordsEventsAndFeedsTrunkChat() {
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(18L);
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(dmIdentity);

        ChannelConversationBindingPO binding = new ChannelConversationBindingPO();
        binding.setId(31L);
        binding.setTrunkConversationId(500L);
        when(channelBindingManager.findChatBinding(any())).thenReturn(binding);
        when(conversationService.findOwnedConversation(18L, 500L)).thenReturn(dmConv(500L, 18L, AgentModeEnum.CHAT));

        // 1. 运行中的 PPT 任务既保留用户刚下达的修改指令，又附带实时配图进度（1/2）
        ChannelTaskPO runningPpt = taskPo(1, AgentModeEnum.PPT, 801L, "春季发布会", ChannelTaskStatusEnum.RUNNING, 0L);
        runningPpt.setLatestSummary("收到指令：把第 7 页配图重新生成");
        when(channelTaskManager.listRecentActiveTasks(any(), anyInt())).thenReturn(List.of(runningPpt));

        PptDeckPO imgDeck = sampleDeck(801L, 71L, PptDeckStatusEnum.RUNNING, PptStageEnum.IMAGES);
        PptBlockDTO readyImg = new PptBlockDTO();
        readyImg.setType("image");
        readyImg.setImageUrl("https://cdn.example.com/1.png");
        PptBlockDTO missingImg = new PptBlockDTO();
        missingImg.setType("image");
        missingImg.setImageUrl("");
        PptSlideDTO slide = new PptSlideDTO();
        slide.setPageIndex(7);
        slide.setTitle("核心亮点");
        slide.setBlocks(List.of(readyImg, missingImg));
        imgDeck.setSlidesJson(List.of(slide));
        when(pptDeckManager.findByConversationId(801L)).thenReturn(imgDeck);

        ChannelTaskEventPO evContinue = new ChannelTaskEventPO();
        evContinue.setTaskId(runningPpt.getId());
        evContinue.setTaskSeq(1);
        evContinue.setMode(AgentModeEnum.PPT.getCode());
        evContinue.setEventType(ChannelTaskEventTypeEnum.CONTINUED.getCode());
        evContinue.setActorLabel("AliceDM");
        evContinue.setSummary("收到指令：把第 7 页配图重新生成");
        evContinue.setCreatedAt(OffsetDateTime.now());
        when(channelTaskManager.listRecentWindowEvents(any(), eq(List.of(runningPpt.getId())), anyInt()))
                .thenReturn(List.of(evContinue));

        doReturn(ChannelRouteDecision.directChat("刚才让你改的第 7 页弄得怎么样了？"))
                .when(channelRouter).route(argThat(p ->
                        "刚才让你改的第 7 页弄得怎么样了？".equals(p.getRawText())
                                && p.getScope() == ChannelChatScopeEnum.DM
                                && p.isAllowLlmRouter()
                                && List.of(evContinue).equals(p.getRecentEvents())));

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_feedback_trunk_1")
                .messageId("om_fb_t1")
                .externalChatId("oc_dm1")
                .externalUserId("ou_alice")
                .textContent("刚才让你改的第 7 页弄得怎么样了？")
                .build());

        ArgumentCaptor<InternalSubmitTurnParam> trunkCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(trunkCaptor.capture());
        String prefix = trunkCaptor.getValue().getPromptPrefix();
        assertNotNull(prefix);
        assertTrue(prefix.contains("<recent_channel_tasks>"));
        assertTrue(prefix.contains("配图生成中（1/2） ｜ 收到指令：把第 7 页配图重新生成"), "actual=" + prefix);
        assertTrue(prefix.contains("<recent_channel_activity>"));
        assertTrue(prefix.contains("#1(PPT) 收到指令[AliceDM]：收到指令：把第 7 页配图重新生成"));
        assertNotNull(trunkCaptor.getValue().getChannelWindow(), "IM 主干 Chat 必须透传当前窗口以便 L2 inspect_channel_task 做隔离校验");
        assertEquals("feishu", trunkCaptor.getValue().getChannelWindow().getChannelType());
    }

    @Test
    void dmInboundAttachmentUploadsToMinioAndBindsToTaskTurnWhileUnboundGroupFileIsRejected() {
        // 1. 私聊已绑定用户发送 CSV 文件 → 下载入库 MinIO 并传入 Task 分支 attachmentIds
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(18L);
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(dmIdentity);
        when(channelBindingManager.findChatBinding(any())).thenReturn(null);

        byte[] csvBytes = "month,revenue\nJan,120\n".getBytes(StandardCharsets.UTF_8);
        when(feishuStrategy.downloadInboundAttachment(any())).thenReturn(csvBytes);
        when(artifactService.uploadAttachmentBytes(eq(18L), isNull(), eq("sales.csv"), eq("text/csv"), eq(csvBytes)))
                .thenReturn(new ArtifactUploadVO(901L, "sales.csv", "text/csv", (long) csvBytes.length, "ready"));

        ConversationDTO taskConv = dmConv(920L, 18L, AgentModeEnum.TASK);
        when(conversationService.createChannelConversation(any())).thenReturn(taskConv);

        ChannelInboundAttachmentDTO att = ChannelInboundAttachmentDTO.builder()
                .filename("sales.csv")
                .contentType("text/csv")
                .resourceLocator("file_key_1")
                .resourceType("file")
                .sizeBytes((long) csvBytes.length)
                .build();

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_dm_file_1")
                .messageId("om_file_1")
                .externalChatId("oc_dm1")
                .externalUserId("ou_alice")
                .textContent("/task 分析营收并画图")
                .attachments(List.of(att))
                .build());

        ArgumentCaptor<InternalSubmitTurnParam> captor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(captor.capture());
        assertEquals(List.of(901L), captor.getValue().getAttachmentIds());
        assertEquals(920L, captor.getValue().getConversationId());

        // 2. 群聊未绑定用户发送文件 → 拦截并引导 /bind，不下载不建任务
        clearInvocations(feishuStrategy, turnService, artifactService);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(null);

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_grp_file_unbound")
                .messageId("om_file_2")
                .externalChatId("oc_grp1")
                .externalGroupId("oc_grp1")
                .externalUserId("ou_guest")
                .textContent("帮我分析这个表格")
                .attachments(List.of(att))
                .build());

        verify(feishuStrategy).sendTextReply(argThat(r -> r.getText().contains("/bind")));
        verify(feishuStrategy, never()).downloadInboundAttachment(any());
        verifyNoInteractions(turnService, artifactService);
    }

    @Test
    void dmTextlessPdfStagesInPendingInboxAndNextInstructionConsumesIt() {
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(18L);
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(dmIdentity);
        when(channelBindingManager.findChatBinding(any())).thenReturn(null);

        byte[] pdfBytes = "%PDF-1.4\nhello".getBytes(StandardCharsets.UTF_8);
        when(feishuStrategy.downloadInboundAttachment(any())).thenReturn(pdfBytes);
        when(artifactService.uploadAttachmentBytes(eq(18L), isNull(), eq("annual.pdf"), isNull(), eq(pdfBytes)))
                .thenReturn(new ArtifactUploadVO(902L, "annual.pdf", "application/pdf", (long) pdfBytes.length, "ready"));

        ChannelInboundAttachmentDTO pdfAtt = ChannelInboundAttachmentDTO.builder()
                .filename("annual.pdf")
                .resourceLocator("file_key_pdf")
                .resourceType("file")
                .sourceMessageId("om_pdf_1")
                .build();

        // 1. 仅发送 PDF（无文字）→ 归档并暂存，提示用户输入需求，不盲目启动任务
        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_dm_pdf_stage")
                .messageId("om_pdf_1")
                .externalChatId("oc_dm_stage")
                .externalUserId("ou_stage")
                .textContent("")
                .attachments(List.of(pdfAtt))
                .messageRefKey("om_pdf_1")
                .build());

        verify(feishuStrategy).sendTextReply(argThat(r -> r.getText().contains("annual.pdf") && r.getText().contains("暂存")));
        verifyNoInteractions(turnService);

        // 2. 下一条发送 /ppt 主题 → 自动取出暂存的 annual.pdf 作为参考文档
        ConversationDTO pptConv = dmConv(921L, 18L, AgentModeEnum.PPT);
        when(conversationService.createChannelConversation(any())).thenReturn(pptConv);

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_dm_pdf_consume")
                .messageId("om_txt_2")
                .externalChatId("oc_dm_stage")
                .externalUserId("ou_stage")
                .textContent("/ppt 基于年报做 8 页汇报")
                .build());

        ArgumentCaptor<InternalSubmitTurnParam> captor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(captor.capture());
        assertEquals(List.of(902L), captor.getValue().getAttachmentIds());
        assertEquals(921L, captor.getValue().getConversationId());
    }

    @Test
    void groupQuotedParentPdfFetchesAttachmentOnDemandAndPassesToTaskTurn() {
        ChannelUserIdentityPO grpIdentity = new ChannelUserIdentityPO();
        grpIdentity.setUserId(18L);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(grpIdentity);
        when(channelBindingManager.findChatBinding(any())).thenReturn(null);

        byte[] pdfBytes = "%PDF-1.4\ncontract".getBytes(StandardCharsets.UTF_8);
        ChannelInboundAttachmentDTO quotedPdf = ChannelInboundAttachmentDTO.builder()
                .filename("contract.pdf")
                .resourceLocator("file_key_parent")
                .resourceType("file")
                .sourceMessageId("om_parent_pdf")
                .build();
        when(feishuStrategy.fetchQuotedAttachments("om_parent_pdf")).thenReturn(List.of(quotedPdf));
        when(feishuStrategy.downloadInboundAttachment(any())).thenReturn(pdfBytes);
        when(artifactService.uploadAttachmentBytes(eq(GROUP_BOT_USER_ID), isNull(), eq("contract.pdf"), isNull(), eq(pdfBytes)))
                .thenReturn(new ArtifactUploadVO(903L, "contract.pdf", "application/pdf", (long) pdfBytes.length, "ready"));

        ConversationDTO taskConv = groupConv(922L, AgentModeEnum.TASK, "group:feishu:oc_grp_q");
        when(conversationService.createChannelConversation(any())).thenReturn(taskConv);

        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_grp_quote_pdf")
                .messageId("om_reply_1")
                .externalChatId("oc_grp_q")
                .externalGroupId("oc_grp_q")
                .externalUserId("ou_alice")
                .textContent("/task 总结这份合同的风险点")
                .quotedMessageRefKey("om_parent_pdf")
                .build());

        verify(feishuStrategy).fetchQuotedAttachments("om_parent_pdf");
        ArgumentCaptor<InternalSubmitTurnParam> captor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(captor.capture());
        assertEquals(List.of(903L), captor.getValue().getAttachmentIds());
    }

    @Test
    void feishuPostRichTextExtractsAttachmentsWithSourceMessageId() {
        String postJson = """
                {"zh_cn":{"title":"周报","content":[[{"tag":"text","text":"请看截图"},{"tag":"img","image_key":"img_v3_12345678"}]]}}
                """;
        List<ChannelInboundAttachmentDTO> postImgs = com.mcc.webagent.rpc.http.FeishuBotHttpClient
                .parseAttachments("post", postJson, "om_post_1");
        assertEquals(1, postImgs.size());
        assertEquals("img_v3_12345678", postImgs.get(0).getResourceLocator());
        assertEquals("om_post_1", postImgs.get(0).getSourceMessageId());
    }
}
