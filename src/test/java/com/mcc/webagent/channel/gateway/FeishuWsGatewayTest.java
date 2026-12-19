package com.mcc.webagent.channel.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lark.oapi.event.model.Header;
import com.lark.oapi.service.im.v1.model.EventMessage;
import com.lark.oapi.service.im.v1.model.EventSender;
import com.lark.oapi.service.im.v1.model.MentionEvent;
import com.lark.oapi.service.im.v1.model.P2MessageReceiveV1;
import com.lark.oapi.service.im.v1.model.P2MessageReceiveV1Data;
import com.lark.oapi.service.im.v1.model.UserId;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.rpc.http.FeishuBotHttpClient;
import com.mcc.webagent.service.ChannelIngressService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.concurrent.ExecutorService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * {@link FeishuWsGateway} 单元测试：验证真实 SDK 事件解析、群聊 {@code @bot} 校验与剥离、
 * 保留人类 {@code @name}、非文本标记、机器人自回环过滤与禁用态零启动。
 *
 * @author web-agent
 * @since 2026-12-06
 */
class FeishuWsGatewayTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private WebAgentProperties properties;
    private FeishuBotHttpClient httpClient;
    private ChannelIngressService ingressService;
    private ExecutorService channelExecutor;
    private FeishuWsGateway gateway;

    @BeforeEach
    void setUp() {
        properties = new WebAgentProperties();
        properties.getChannel().getFeishu().setAppId("cli_abc");
        httpClient = mock(FeishuBotHttpClient.class);
        ingressService = mock(ChannelIngressService.class);
        channelExecutor = mock(ExecutorService.class);
        doAnswer(inv -> {
            ((Runnable) inv.getArgument(0)).run();
            return null;
        }).when(channelExecutor).submit(any(Runnable.class));

        gateway = new FeishuWsGateway(properties, httpClient, ingressService, channelExecutor);
        gateway.cachedBotOpenId = "ou_bot";
    }

    @Test
    void shouldCleanBotMentionPreserveHumanMentionAndDispatchGroupText() {
        MentionEvent botMention = mention("@_user_1", "ou_bot", "Epsilon");
        MentionEvent humanMention = mention("@_user_2", "ou_alice", "Alice");

        P2MessageReceiveV1 event = buildEvent(
                "cli_abc", "evt_1", "user", "ou_123", "on_999",
                "om_888", "oc_grp1", "group", "text",
                "{\"text\":\"@_user_1 帮 @_user_2 总结这份会议纪要\"}",
                new MentionEvent[]{botMention, humanMention});

        gateway.handleReceiveEvent(event);

        ArgumentCaptor<ChannelInboundMessageDTO> captor = ArgumentCaptor.forClass(ChannelInboundMessageDTO.class);
        verify(ingressService).handleInbound(captor.capture());
        ChannelInboundMessageDTO dto = captor.getValue();
        assertEquals(ChannelTypeEnum.FEISHU, dto.getChannelType());
        assertEquals(ChannelChatScopeEnum.GROUP, dto.getChatScope());
        assertEquals("oc_grp1", dto.getExternalGroupId());
        assertEquals("ou_123", dto.getExternalUserId());
        assertEquals("on_999", dto.getUnionId());
        assertEquals("帮 @Alice 总结这份会议纪要", dto.getTextContent());
        assertFalse(dto.isUnsupportedMessageType());
    }

    @Test
    void shouldIgnoreGroupMessageNotMentioningBotAndFilterBotSelfLoop() {
        // 群聊只 @ 其他人，未 @ 本机器人 → 静默忽略
        P2MessageReceiveV1 otherMention = buildEvent(
                "cli_abc", "evt_other", "user", "ou_123", null,
                "om_1", "oc_grp1", "group", "text",
                "{\"text\":\"@_user_1 你好\"}",
                new MentionEvent[]{mention("@_user_1", "ou_someone_else", "Bob")});
        gateway.handleReceiveEvent(otherMention);

        // 机器人自发消息（senderType = app）→ 过滤防自回环
        P2MessageReceiveV1 botSelf = buildEvent(
                "cli_abc", "evt_bot", "app", "ou_bot", null,
                "om_2", "oc_grp1", "group", "text",
                "{\"text\":\"hi\"}",
                new MentionEvent[]{mention("@_user_1", "ou_bot", "Epsilon")});
        gateway.handleReceiveEvent(botSelf);

        verifyNoInteractions(ingressService);
    }

    @Test
    void shouldFlagUnsupportedNonTextDmMessageAndParseFileOrImageAttachments() {
        // 1. 不支持的音频消息仍标记 unsupportedMessageType=true
        P2MessageReceiveV1 audioEvent = buildEvent(
                "cli_abc", "evt_audio", "user", "ou_123", null,
                "om_890", "oc_p2p1", "p2p", "audio",
                "{\"file_key\":\"audio_v3_xxx\"}",
                null);

        gateway.handleReceiveEvent(audioEvent);

        ArgumentCaptor<ChannelInboundMessageDTO> captor = ArgumentCaptor.forClass(ChannelInboundMessageDTO.class);
        verify(ingressService).handleInbound(captor.capture());
        ChannelInboundMessageDTO dto = captor.getValue();
        assertEquals(ChannelChatScopeEnum.DM, dto.getChatScope());
        assertTrue(dto.isUnsupportedMessageType());
        assertEquals("ou_123", dto.resolveBindingChatId());
        assertEquals("oc_p2p1", dto.getExternalChatId());

        // 2. 图片与文件消息解析为 InboundAttachment，unsupportedMessageType=false
        clearInvocations(ingressService);
        P2MessageReceiveV1 imageEvent = buildEvent(
                "cli_abc", "evt_img", "user", "ou_123", null,
                "om_891", "oc_p2p1", "p2p", "image",
                "{\"image_key\":\"img_v3_xxx\"}",
                null);
        gateway.handleReceiveEvent(imageEvent);

        ArgumentCaptor<ChannelInboundMessageDTO> imgCaptor = ArgumentCaptor.forClass(ChannelInboundMessageDTO.class);
        verify(ingressService).handleInbound(imgCaptor.capture());
        ChannelInboundMessageDTO imgDto = imgCaptor.getValue();
        assertFalse(imgDto.isUnsupportedMessageType());
        assertEquals(1, imgDto.getAttachments().size());
        assertEquals("img_v3_xxx", imgDto.getAttachments().get(0).getResourceLocator());
        assertEquals("image", imgDto.getAttachments().get(0).getResourceType());

        clearInvocations(ingressService);
        P2MessageReceiveV1 fileEvent = buildEvent(
                "cli_abc", "evt_file", "user", "ou_123", null,
                "om_892", "oc_p2p1", "p2p", "file",
                "{\"file_key\":\"file_v3_abc\",\"file_name\":\"report.csv\"}",
                null);
        gateway.handleReceiveEvent(fileEvent);

        ArgumentCaptor<ChannelInboundMessageDTO> fileCaptor = ArgumentCaptor.forClass(ChannelInboundMessageDTO.class);
        verify(ingressService).handleInbound(fileCaptor.capture());
        ChannelInboundMessageDTO fileDto = fileCaptor.getValue();
        assertFalse(fileDto.isUnsupportedMessageType());
        assertEquals("report.csv", fileDto.getAttachments().get(0).getFilename());
        assertEquals("file_v3_abc", fileDto.getAttachments().get(0).getResourceLocator());
        assertEquals("file", fileDto.getAttachments().get(0).getResourceType());
    }

    @Test
    void shouldNotStartWhenDisabledInPropertiesAndNormalizeSdkDomain() {
        properties.getChannel().getFeishu().setEnabled(false);
        gateway.start();
        assertFalse(gateway.isRunning());
        verifyNoInteractions(httpClient, ingressService, channelExecutor);
        gateway.stop();

        assertEquals("https://open.feishu.cn", FeishuBotHttpClient.resolveSdkDomain("https://open.feishu.cn/open-apis"));
        assertEquals("https://open.feishu.cn", FeishuBotHttpClient.resolveSdkDomain("https://open.feishu.cn/open-apis/"));
        assertEquals("https://open.larksuite.com", FeishuBotHttpClient.resolveSdkDomain("https://open.larksuite.com/open-apis"));
        assertEquals("https://open.feishu.cn", FeishuBotHttpClient.resolveSdkDomain(""));
    }

    private static MentionEvent mention(String key, String openId, String name) {
        UserId uid = new UserId();
        uid.setOpenId(openId);
        MentionEvent m = new MentionEvent();
        m.setKey(key);
        m.setId(uid);
        m.setName(name);
        return m;
    }

    private static P2MessageReceiveV1 buildEvent(
            String appId,
            String eventId,
            String senderType,
            String openId,
            String unionId,
            String msgId,
            String chatId,
            String chatType,
            String msgType,
            String content,
            MentionEvent[] mentions) {
        Header header = new Header();
        header.setAppId(appId);
        header.setEventId(eventId);

        UserId uid = new UserId();
        uid.setOpenId(openId);
        uid.setUnionId(unionId);

        EventSender sender = new EventSender();
        sender.setSenderType(senderType);
        sender.setSenderId(uid);

        EventMessage message = new EventMessage();
        message.setMessageId(msgId);
        message.setChatId(chatId);
        message.setChatType(chatType);
        message.setMessageType(msgType);
        message.setContent(content);
        message.setMentions(mentions);

        P2MessageReceiveV1Data data = new P2MessageReceiveV1Data();
        data.setSender(sender);
        data.setMessage(message);

        P2MessageReceiveV1 event = new P2MessageReceiveV1();
        event.setHeader(header);
        event.setEvent(data);
        return event;
    }
}
