package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.event.TurnCompletionCallback;
import com.mcc.webagent.agent.event.TurnCompletionResult;
import com.mcc.webagent.channel.router.ChannelCommandRouter;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelIdentityScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.PptStageEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ChannelBindingManager;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.model.dto.ArtifactDownloadDTO;
import com.mcc.webagent.model.dto.ChannelBindConsumeResultDTO;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.dto.ChannelOutboundReplyDTO;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.param.ChannelBindByCodeParam;
import com.mcc.webagent.model.param.ChannelFileReplyParam;
import com.mcc.webagent.model.param.CreateChannelConversationParam;
import com.mcc.webagent.model.param.InternalSubmitTurnParam;
import com.mcc.webagent.model.param.SiteVersionParam;
import com.mcc.webagent.model.po.ChannelConversationBindingPO;
import com.mcc.webagent.model.po.ChannelUserIdentityPO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.model.po.UserPO;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * {@link ChannelIngressServiceImpl} 全链路编排单元测试：
 * 覆盖 DM 未绑定引导、{@code /bind} 绑定换绑、群聊免绑定 3 级 speakerLabel、
 * P1 群 PPT 按目标模式判权（含 {@code READY} 后未绑定闲聊切回 {@code CHAT} 不穿透 {@code PptModeHandler}）、
 * P2 重任务即时占位 ACK、群/私聊 PPT 与 WebApp 差异交付、Web 软删 404 自愈、去重/冲突以及本轮 blocks 产物提取。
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
    private ChannelCommandRouter commandRouter;
    private ChannelBindService channelBindService;
    private ChannelBindingManager channelBindingManager;
    private UserAccountManager userAccountManager;
    private ConversationService conversationService;
    private TurnService turnService;
    private PptDeckManager pptDeckManager;
    private ArtifactService artifactService;
    private SiteService siteService;
    private PublishService publishService;
    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOps;
    private ChannelIngressServiceImpl ingressService;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        properties = new WebAgentProperties();
        properties.getChannel().setPublicBaseUrl("https://www.epsilon.beauty");
        properties.getChannel().setGroupBotUserId(GROUP_BOT_USER_ID);
        properties.getChannel().setAllowUnboundGroupChat(true);
        properties.getChannel().setGroupHourlyChatLimit(60);
        properties.getChannel().setGroupHourlyPptLimit(5);
        properties.getChannel().setGroupHourlyWebLimit(3);

        jwtUtils = new JwtUtils(properties);
        jwtUtils.init();

        qqStrategy = mock(ChannelAdapterStrategy.class);
        when(qqStrategy.channelType()).thenReturn(ChannelTypeEnum.QQ_BOT);
        when(qqStrategy.isEnabled()).thenReturn(true);
        when(qqStrategy.appId()).thenReturn("qq_app_1");
        when(qqStrategy.prefersPublicFileUrl(argThat(url -> url != null && url.startsWith("https://"))))
                .thenReturn(true);

        feishuStrategy = mock(ChannelAdapterStrategy.class);
        when(feishuStrategy.channelType()).thenReturn(ChannelTypeEnum.FEISHU);
        when(feishuStrategy.isEnabled()).thenReturn(true);
        when(feishuStrategy.appId()).thenReturn("cli_fs_1");

        adapterExecutor = new ChannelAdapterExecutor(List.of(qqStrategy, feishuStrategy));
        commandRouter = new ChannelCommandRouter();
        channelBindService = mock(ChannelBindService.class);
        channelBindingManager = mock(ChannelBindingManager.class);
        userAccountManager = mock(UserAccountManager.class);
        conversationService = mock(ConversationService.class);
        turnService = mock(TurnService.class);
        pptDeckManager = mock(PptDeckManager.class);
        artifactService = mock(ArtifactService.class);
        siteService = mock(SiteService.class);
        publishService = mock(PublishService.class);

        redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(Boolean.TRUE);
        when(valueOps.increment(anyString())).thenReturn(1L);

        ObjectProvider<StringRedisTemplate> redisProvider = mock(ObjectProvider.class);
        when(redisProvider.getIfAvailable()).thenReturn(redisTemplate);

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
                jwtUtils,
                adapterExecutor,
                commandRouter,
                channelBindService,
                channelBindingManager,
                userAccountManager,
                conversationService,
                turnService,
                pptDeckManager,
                artifactService,
                siteService,
                publishService,
                redisProvider);
    }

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
        verifyNoInteractions(turnService);
        verify(redisTemplate).execute(eq(ChannelIngressServiceImpl.RELEASE_CHAT_LOCK_SCRIPT), anyList(), anyString());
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
                .textContent("/web 绕过封禁建站")
                .build();

        ingressService.handleInbound(inbound);

        verify(feishuStrategy).sendTextReply(argThat(r -> r.getText().contains("已停用")));
        verifyNoInteractions(turnService);
        verifyNoInteractions(conversationService);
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
        verifyNoInteractions(turnService);
        verifyNoInteractions(conversationService);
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

        ArgumentCaptor<CreateChannelConversationParam> convCaptor =
                ArgumentCaptor.forClass(CreateChannelConversationParam.class);
        verify(conversationService).createChannelConversation(convCaptor.capture());
        assertEquals(GROUP_BOT_USER_ID, convCaptor.getValue().getOwnerUserId());
        assertEquals(AgentModeEnum.CHAT, convCaptor.getValue().getMode());
        assertEquals(ChannelChatScopeEnum.GROUP, convCaptor.getValue().getSourceScope());
        assertEquals("group:qq_bot:grp9", convCaptor.getValue().getAgentUserKey());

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

        // 普通 CHAT 不发重任务占位 ACK
        verify(qqStrategy, never()).sendTextReply(any());

        // 触发终态回调回推助手正文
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

        ChannelInboundMessageDTO unboundPpt = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_gp_1")
                .messageId("msg_gp1")
                .externalChatId("grp9")
                .externalGroupId("grp9")
                .externalUserId("m_unbound")
                .textContent("/ppt 季度复盘")
                .build();
        ingressService.handleInbound(unboundPpt);
        verify(qqStrategy).sendTextReply(argThat(r -> r.getText().contains("/bind")));
        verifyNoInteractions(turnService);

        // 2. 未绑定用户在 OUTLINE_DRAFT 阶段喊「确认」→ 拦截提示先 /bind
        ChannelConversationBindingPO pptBinding = new ChannelConversationBindingPO();
        pptBinding.setId(31L);
        pptBinding.setActiveConversationId(601L);
        when(channelBindingManager.findChatBinding(any())).thenReturn(pptBinding);
        ConversationDTO pptConv = groupConv(601L, AgentModeEnum.PPT, "group:qq_bot:grp9");
        when(conversationService.findOwnedConversation(GROUP_BOT_USER_ID, 601L)).thenReturn(pptConv);
        PptDeckPO draftDeck = sampleDeck(601L, 77L, PptDeckStatusEnum.OUTLINE_DRAFT, PptStageEnum.OUTLINE);
        when(pptDeckManager.findByConversationId(601L)).thenReturn(draftDeck);

        ChannelInboundMessageDTO unboundConfirm = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_gp_2")
                .messageId("msg_gp2")
                .externalChatId("grp9")
                .externalGroupId("grp9")
                .externalUserId("m_unbound")
                .textContent("确认")
                .build();
        ingressService.handleInbound(unboundConfirm);
        verify(qqStrategy, times(2)).sendTextReply(argThat(r -> r.getText().contains("/bind")));
        verifyNoInteractions(turnService);

        // 3. 已绑定用户发 /ppt → 创建群 PPT 会话、P2 秒回占位 ACK、大纲回调回推权威大纲、READY 回调直传 + HMAC 直链且不含 /c/{convId}
        clearInvocations(qqStrategy);
        ChannelUserIdentityPO boundId = new ChannelUserIdentityPO();
        boundId.setUserId(42L);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(boundId);
        UserPO alice = new UserPO();
        alice.setId(42L);
        alice.setNickname("产品Alice");
        when(userAccountManager.findActiveUserById(42L)).thenReturn(alice);
        when(conversationService.createChannelConversation(any())).thenReturn(pptConv);

        ChannelInboundMessageDTO boundStartPpt = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_gp_3")
                .messageId("msg_gp3")
                .externalChatId("grp9")
                .externalGroupId("grp9")
                .externalUserId("m_alice")
                .textContent("/ppt 季度复盘")
                .build();
        ingressService.handleInbound(boundStartPpt);

        ArgumentCaptor<InternalSubmitTurnParam> turnCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(turnCaptor.capture());
        assertEquals("[发言人: 产品Alice] ", turnCaptor.getValue().getPromptPrefix());

        // P2：重任务受理后立即秒回占位 ACK
        verify(qqStrategy, times(1)).sendTextReply(argThat(r -> r.getText().contains("已收到")));

        TurnCompletionCallback callback = turnCaptor.getValue().getCompletionCallback();
        // 大纲阶段回调 → 确定性输出权威大纲
        callback.onComplete(new TurnCompletionResult(
                601L, 1001L, AgentModeEnum.PPT, TurnStatusEnum.DONE, null,
                "我已为你生成大纲", null, null, 77L, "outline"));
        verify(qqStrategy).sendTextReply(argThat(r ->
                r.getText().contains("1. 封面：年度复盘") && r.getText().contains("确认")));

        // READY 阶段回调 → QQ 公网 HTTPS 走 url 富媒体（零字节读取），并附 HMAC .pptx 直链，绝不发 /c/601
        callback.onComplete(new TurnCompletionResult(
                601L, 1002L, AgentModeEnum.PPT, TurnStatusEnum.DONE, null,
                "PPT 已渲染完成", null, null, 77L, "ready"));

        ArgumentCaptor<ChannelFileReplyParam> fileCaptor = ArgumentCaptor.forClass(ChannelFileReplyParam.class);
        verify(qqStrategy).sendFileReply(fileCaptor.capture());
        String signedUrl = fileCaptor.getValue().getPublicSignedUrl();
        assertTrue(signedUrl.contains("/api/artifacts/77/public-download/") && signedUrl.endsWith("/deck-77.pptx"));
        assertFalse(signedUrl.contains("?"));
        assertNull(fileCaptor.getValue().getFileBytes());

        ArgumentCaptor<ChannelOutboundReplyDTO> allTextReplies = ArgumentCaptor.forClass(ChannelOutboundReplyDTO.class);
        verify(qqStrategy, times(3)).sendTextReply(allTextReplies.capture());
        String readyText = allTextReplies.getAllValues().get(2).getText();
        assertTrue(readyText.contains("/api/artifacts/77/public-download/") && readyText.contains("/deck-77.pptx"));
        assertFalse(readyText.contains("/c/601"), "群聊 PPT 绝不可下发会 403 的 /c/{convId} 链接");
        verifyNoInteractions(artifactService);
    }

    @Test
    void p1UnboundGroupChatAfterPptReadyMustNotPenetratePptModeHandler() {
        // 群聊活跃指针仍指向已 READY 的 PPT 会话 601
        ChannelConversationBindingPO pptBinding = new ChannelConversationBindingPO();
        pptBinding.setId(32L);
        pptBinding.setActiveConversationId(601L);
        when(channelBindingManager.findChatBinding(any())).thenReturn(pptBinding);
        ConversationDTO readyPptConv = groupConv(601L, AgentModeEnum.PPT, "group:qq_bot:grp9");
        when(conversationService.findOwnedConversation(GROUP_BOT_USER_ID, 601L)).thenReturn(readyPptConv);
        PptDeckPO readyDeck = sampleDeck(601L, 77L, PptDeckStatusEnum.READY, PptStageEnum.RENDER);
        when(pptDeckManager.findByConversationId(601L)).thenReturn(readyDeck);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(null);

        ConversationDTO newGroupChatConv = groupConv(701L, AgentModeEnum.CHAT, "group:qq_bot:grp9");
        when(conversationService.createChannelConversation(any())).thenReturn(newGroupChatConv);

        ChannelInboundMessageDTO casualChat = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_p1_ready_chat")
                .messageId("msg_p1")
                .externalChatId("grp9")
                .externalGroupId("grp9")
                .externalUserId("m_unbound_guest")
                .externalNickname("路人甲")
                .textContent("中午吃什么好？")
                .build();

        ingressService.handleInbound(casualChat);

        // 必须新建 CHAT 会话并切换群指针，严禁将未绑定用户投入 PPT 会话 601！
        ArgumentCaptor<CreateChannelConversationParam> createCaptor =
                ArgumentCaptor.forClass(CreateChannelConversationParam.class);
        verify(conversationService).createChannelConversation(createCaptor.capture());
        assertEquals(AgentModeEnum.CHAT, createCaptor.getValue().getMode());
        assertEquals(GROUP_BOT_USER_ID, createCaptor.getValue().getOwnerUserId());
        assertEquals("group:qq_bot:grp9", createCaptor.getValue().getAgentUserKey());

        verify(channelBindingManager).upsertChatBinding(argThat(p -> Long.valueOf(701L).equals(p.getActiveConversationId())));

        ArgumentCaptor<InternalSubmitTurnParam> turnCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(turnCaptor.capture());
        assertEquals(701L, turnCaptor.getValue().getConversationId());
        assertEquals("[发言人: 路人甲] ", turnCaptor.getValue().getPromptPrefix());
        // 切回普通 CHAT 不发 PPT 占位 ACK
        verify(qqStrategy, never()).sendTextReply(any());
    }

    @Test
    void p1UnboundGroupChatDuringActiveWebAppMustNotPenetrateWebAppModeHandler() {
        ChannelConversationBindingPO webBinding = new ChannelConversationBindingPO();
        webBinding.setId(33L);
        webBinding.setActiveConversationId(602L);
        when(channelBindingManager.findChatBinding(any())).thenReturn(webBinding);
        ConversationDTO activeWebConv = groupConv(602L, AgentModeEnum.WEB_APP, "group:qq_bot:grp9");
        when(conversationService.findOwnedConversation(GROUP_BOT_USER_ID, 602L)).thenReturn(activeWebConv);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(null);

        // 1. 未绑定成员发 /web publish → 拦截要求 /bind
        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_p1_web_pub_unbound")
                .messageId("msg_wp1")
                .externalChatId("grp9")
                .externalGroupId("grp9")
                .externalUserId("m_unbound_guest")
                .textContent("/web publish")
                .build());
        verify(qqStrategy).sendTextReply(argThat(r -> r.getText().contains("/bind")));
        verifyNoInteractions(publishService);
        verifyNoInteractions(turnService);

        // 2. 未绑定成员发普通闲聊 → 切回新建群 CHAT 会话，严禁穿透 WebAppModeHandler
        clearInvocations(qqStrategy);
        ConversationDTO freshChat = groupConv(702L, AgentModeEnum.CHAT, "group:qq_bot:grp9");
        when(conversationService.createChannelConversation(any())).thenReturn(freshChat);
        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId("qq_app_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_p1_web_chat_unbound")
                .messageId("msg_wp2")
                .externalChatId("grp9")
                .externalGroupId("grp9")
                .externalUserId("m_unbound_guest")
                .externalNickname("路人乙")
                .textContent("明天几点开会？")
                .build());
        verify(conversationService).createChannelConversation(argThat(p -> p.getMode() == AgentModeEnum.CHAT));
        verify(turnService).submitInternalTurn(argThat(p -> Long.valueOf(702L).equals(p.getConversationId())));
        verify(qqStrategy, never()).sendTextReply(any());
    }

    @Test
    void groupWebRequiresBindingAndSupportsBuildPublishAndDmWebPublish() {
        // 1. 群聊未绑定用户发 /web → 拦截提示先 /bind
        when(channelBindingManager.findChatBinding(any())).thenReturn(null);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(null);
        ChannelInboundMessageDTO unboundGrpWeb = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_gw_unbound")
                .messageId("om_gw0")
                .externalChatId("oc_grp1")
                .externalGroupId("oc_grp1")
                .externalUserId("ou_guest")
                .textContent("/web 做一个咖啡店官网")
                .build();
        ingressService.handleInbound(unboundGrpWeb);
        verify(feishuStrategy).sendTextReply(argThat(r -> r.getText().contains("/bind")));
        verifyNoInteractions(turnService);

        // 2. 群聊已绑定成员发 /web → 在 groupBotUserId 下构建，终态引导 /web publish 且不下发 /c/{convId}
        clearInvocations(feishuStrategy);
        ChannelUserIdentityPO grpBound = new ChannelUserIdentityPO();
        grpBound.setUserId(18L);
        when(channelBindingManager.findActiveIdentityForGroup(any())).thenReturn(grpBound);

        ConversationDTO grpWebConv = groupConv(807L, AgentModeEnum.WEB_APP, "group:feishu:oc_grp1");
        when(conversationService.createChannelConversation(any())).thenReturn(grpWebConv);

        ChannelInboundMessageDTO boundGrpWeb = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_gw_bound")
                .messageId("om_gw1")
                .externalChatId("oc_grp1")
                .externalGroupId("oc_grp1")
                .externalUserId("ou_alice")
                .textContent("/web 做一个咖啡店官网")
                .build();
        ingressService.handleInbound(boundGrpWeb);

        ArgumentCaptor<InternalSubmitTurnParam> grpTurnCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(grpTurnCaptor.capture());
        assertEquals(GROUP_BOT_USER_ID, grpTurnCaptor.getValue().getUserId());
        verify(feishuStrategy).sendTextReply(argThat(r -> r.getText().contains("已收到")));

        grpTurnCaptor.getValue().getCompletionCallback().onComplete(new TurnCompletionResult(
                807L, 1001L, AgentModeEnum.WEB_APP, TurnStatusEnum.DONE, null,
                "已为你构建极简风格咖啡店官网。", 77L, 1, null, null));

        ArgumentCaptor<ChannelOutboundReplyDTO> grpReplies = ArgumentCaptor.forClass(ChannelOutboundReplyDTO.class);
        verify(feishuStrategy, times(2)).sendTextReply(grpReplies.capture());
        String grpDoneReply = grpReplies.getAllValues().get(1).getText();
        assertTrue(grpDoneReply.contains("/web publish"));
        assertFalse(grpDoneReply.contains("/c/807"), "群聊建站不应下发会 403 的 /c/{convId}");

        // 3. 群聊已绑定成员发 /web publish → 调用 publishService 发布并返回全群免登公开链接
        clearInvocations(feishuStrategy);
        ChannelConversationBindingPO grpBinding = new ChannelConversationBindingPO();
        grpBinding.setId(41L);
        grpBinding.setActiveConversationId(807L);
        when(channelBindingManager.findChatBinding(any())).thenReturn(grpBinding);
        when(conversationService.findOwnedConversation(GROUP_BOT_USER_ID, 807L)).thenReturn(grpWebConv);
        SiteDTO grpSite = new SiteDTO();
        grpSite.setId(77L);
        grpSite.setUserId(GROUP_BOT_USER_ID);
        grpSite.setPreviewVersion(1);
        when(siteService.findByConversationId(807L)).thenReturn(grpSite);
        when(publishService.publish(new SiteVersionParam(GROUP_BOT_USER_ID, 77L, null)))
                .thenReturn(new PublishResultVO(77L, 1, "/sites/900/77/"));

        ChannelInboundMessageDTO grpPublish = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.GROUP)
                .eventId("evt_gw_pub")
                .messageId("om_gw2")
                .externalChatId("oc_grp1")
                .externalGroupId("oc_grp1")
                .externalUserId("ou_alice")
                .textContent("/web publish")
                .build();
        ingressService.handleInbound(grpPublish);

        verify(feishuStrategy).sendTextReply(argThat(r ->
                r.getText().contains("https://www.epsilon.beauty/sites/900/77/")
                        && !r.getText().contains("/c/807")));

        // 4. DM 已绑定用户 /web 构建 + /web publish v1 → 下发公开链接与 /c/808 工作台链接
        clearInvocations(feishuStrategy, turnService);
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(18L);
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(dmIdentity);
        when(channelBindingManager.findChatBinding(any())).thenReturn(null);

        ConversationDTO dmWebConv = new ConversationDTO();
        dmWebConv.setId(808L);
        dmWebConv.setUserId(18L);
        dmWebConv.setMode(AgentModeEnum.WEB_APP.getCode());
        dmWebConv.setSourceChannel(ChannelTypeEnum.FEISHU.getCode());
        dmWebConv.setSourceScope(ChannelChatScopeEnum.DM.getCode());
        when(conversationService.createChannelConversation(any())).thenReturn(dmWebConv);

        ChannelInboundMessageDTO dmWeb = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_dw_1")
                .messageId("om_dw1")
                .externalChatId("oc_dm1")
                .externalGroupId("")
                .externalUserId("ou_alice")
                .textContent("/web 做一个咖啡店官网")
                .build();
        ingressService.handleInbound(dmWeb);

        ArgumentCaptor<InternalSubmitTurnParam> turnCaptor = ArgumentCaptor.forClass(InternalSubmitTurnParam.class);
        verify(turnService).submitInternalTurn(turnCaptor.capture());
        verify(feishuStrategy).sendTextReply(argThat(r -> r.getText().contains("已收到")));

        turnCaptor.getValue().getCompletionCallback().onComplete(new TurnCompletionResult(
                808L, 1001L, AgentModeEnum.WEB_APP, TurnStatusEnum.DONE, null,
                "已为你构建极简风格咖啡店官网。", 99L, 1, null, null));

        ArgumentCaptor<ChannelOutboundReplyDTO> replies = ArgumentCaptor.forClass(ChannelOutboundReplyDTO.class);
        verify(feishuStrategy, times(2)).sendTextReply(replies.capture());
        String finalReply = replies.getAllValues().get(1).getText();
        assertTrue(finalReply.contains("https://www.epsilon.beauty/c/808"));
        assertTrue(finalReply.contains("v1"));
        assertTrue(finalReply.contains("/web publish"));

        clearInvocations(feishuStrategy);
        ChannelConversationBindingPO dmBinding = new ChannelConversationBindingPO();
        dmBinding.setId(42L);
        dmBinding.setActiveConversationId(808L);
        when(channelBindingManager.findChatBinding(any())).thenReturn(dmBinding);
        when(conversationService.findOwnedConversation(18L, 808L)).thenReturn(dmWebConv);
        SiteDTO dmSite = new SiteDTO();
        dmSite.setId(99L);
        dmSite.setUserId(18L);
        dmSite.setPreviewVersion(1);
        when(siteService.findByConversationId(808L)).thenReturn(dmSite);
        when(publishService.publish(new SiteVersionParam(18L, 99L, 1)))
                .thenReturn(new PublishResultVO(99L, 1, "/sites/18/99/"));

        ChannelInboundMessageDTO dmPublish = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_dw_pub")
                .messageId("om_dw2")
                .externalChatId("oc_dm1")
                .externalGroupId("")
                .externalUserId("ou_alice")
                .textContent("/web publish v1")
                .build();
        ingressService.handleInbound(dmPublish);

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

        ConversationDTO dmPptConv = new ConversationDTO();
        dmPptConv.setId(809L);
        dmPptConv.setUserId(18L);
        dmPptConv.setMode(AgentModeEnum.PPT.getCode());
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

        ChannelInboundMessageDTO dmPpt = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_dp_1")
                .messageId("om_dp1")
                .externalChatId("oc_dm1")
                .externalGroupId("")
                .externalUserId("ou_alice")
                .textContent("/ppt 季度复盘")
                .build();
        ingressService.handleInbound(dmPpt);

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
        assertTrue(readyReply.contains("/api/artifacts/88/public-download/") && readyReply.contains("/deck-88.pptx"));
        assertFalse(readyReply.contains("?exp="));
        assertTrue(readyReply.contains("https://www.epsilon.beauty/c/809"));
    }

    @Test
    void softDeletedConversationPointerSelfHealsAndCreatesFreshConversation() {
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(18L);
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(dmIdentity);

        ChannelConversationBindingPO staleBinding = new ChannelConversationBindingPO();
        staleBinding.setId(55L);
        staleBinding.setActiveConversationId(404L);
        when(channelBindingManager.findChatBinding(any())).thenReturn(staleBinding);
        when(conversationService.findOwnedConversation(18L, 404L))
                .thenThrow(BusinessException.notFound("会话不存在：404"));

        ConversationDTO freshConv = new ConversationDTO();
        freshConv.setId(909L);
        freshConv.setUserId(18L);
        freshConv.setMode(AgentModeEnum.CHAT.getCode());
        when(conversationService.createChannelConversation(any())).thenReturn(freshConv);

        ChannelInboundMessageDTO inbound = ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId("cli_fs_1")
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_heal_1")
                .messageId("om_h1")
                .externalChatId("oc_dm1")
                .externalGroupId("")
                .externalUserId("ou_alice")
                .textContent("继续聊刚才的话题")
                .build();

        ingressService.handleInbound(inbound);

        verify(channelBindingManager).clearActiveConversation(55L);
        verify(conversationService).createChannelConversation(any());
        verify(channelBindingManager).upsertChatBinding(argThat(p -> Long.valueOf(909L).equals(p.getActiveConversationId())));
        verify(turnService).submitInternalTurn(argThat(p -> Long.valueOf(909L).equals(p.getConversationId())));
    }

    @Test
    void duplicateEventIgnoredActiveConflictHandledAndBlocksExtractionAndTitleSanitized() {
        // 1. 重复事件直接丢弃
        when(valueOps.setIfAbsent(contains("channel:dedup:"), eq("1"), any(Duration.class))).thenReturn(Boolean.FALSE);
        ingressService.handleInbound(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .chatScope(ChannelChatScopeEnum.DM)
                .eventId("evt_dup")
                .externalUserId("ou_1")
                .textContent("hi")
                .build());
        verify(feishuStrategy, never()).sendTextReply(any());
        verify(feishuStrategy, never()).sendFileReply(any());
        verifyNoInteractions(turnService);

        // 2. TURN_ACTIVE_CONFLICT 礼貌提示忙碌
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(Boolean.TRUE);
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(18L);
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(dmIdentity);
        when(channelBindingManager.findChatBinding(any())).thenReturn(null);
        ConversationDTO conv = new ConversationDTO();
        conv.setId(910L);
        conv.setUserId(18L);
        conv.setMode(AgentModeEnum.CHAT.getCode());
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
                1L, 5L, AgentModeEnum.WEB_APP, TurnStatusEnum.DONE, null,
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
        com.mcc.webagent.manager.AgentStateManager agentStateManager = mock(com.mcc.webagent.manager.AgentStateManager.class);
        java.util.concurrent.ExecutorService directExecutor = mock(java.util.concurrent.ExecutorService.class);

        when(modeRegistry.requireHandler(AgentModeEnum.CHAT)).thenReturn(chatHandler);
        when(modelFactory.hasSlot(com.mcc.webagent.common.enums.ModelSlotEnum.CHAT)).thenReturn(true);
        when(modelFactory.getModelName(com.mcc.webagent.common.enums.ModelSlotEnum.CHAT)).thenReturn("qwen-plus");

        ConversationDTO conv = groupConv(999L, AgentModeEnum.CHAT, "group:feishu:oc_1");
        when(conversationService.findOwnedConversation(GROUP_BOT_USER_ID, 999L)).thenReturn(conv);
        when(agentStateManager.getContextSize("group:feishu:oc_1", "chat-999")).thenReturn(0);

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
                modelFactory,
                turnEventService,
                persistenceManager,
                agentStateManager,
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
}
