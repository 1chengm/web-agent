package com.mcc.webagent.channel.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.rpc.http.FeishuBotHttpClient;
import com.mcc.webagent.service.ChannelIngressService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link FeishuWsGateway} 入站解析、群聊 {@code @} 清洗、非文本标记、机器人自回环过滤与禁用态零启动单元测试。
 *
 * @author web-agent
 * @since 2026-12-05
 */
class FeishuWsGatewayTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldCleanBotMentionAndPreserveOtherHumanMentionNames() {
        List<FeishuWsGateway.MentionMeta> mentions = List.of(
                new FeishuWsGateway.MentionMeta("@_user_1", "ou_bot", "Epsilon", true),
                new FeishuWsGateway.MentionMeta("@_user_2", "ou_alice", "Alice", false));
        String cleaned = FeishuWsGateway.cleanGroupText(
                "@_user_1 帮 @_user_2 总结这份会议纪要", mentions);
        assertEquals("帮 @Alice 总结这份会议纪要", cleaned);
    }

    @Test
    void shouldParseTextPayloadAndFlagUnsupportedNonTextMessage() {
        Optional<ChannelInboundMessageDTO> textMsg = FeishuWsGateway.buildInboundFromEventFields(
                objectMapper, "cli_abc", "evt_1", "user", "ou_123", "on_999",
                "om_888", "oc_grp1", "group", "text",
                "{\"text\":\"@_user_1 /ppt 季度复盘\"}",
                List.of(new FeishuWsGateway.MentionMeta("@_user_1", "ou_bot", "Epsilon", true)));

        assertTrue(textMsg.isPresent());
        assertEquals(ChannelTypeEnum.FEISHU, textMsg.get().getChannelType());
        assertEquals(ChannelChatScopeEnum.GROUP, textMsg.get().getChatScope());
        assertEquals("oc_grp1", textMsg.get().getExternalGroupId());
        assertEquals("ou_123", textMsg.get().getExternalUserId());
        assertEquals("on_999", textMsg.get().getUnionId());
        assertEquals("/ppt 季度复盘", textMsg.get().getTextContent());
        assertFalse(textMsg.get().isUnsupportedMessageType());

        // 非文本消息标记 unsupportedMessageType = true
        Optional<ChannelInboundMessageDTO> imageMsg = FeishuWsGateway.buildInboundFromEventFields(
                objectMapper, "cli_abc", "evt_img", "user", "ou_123", null,
                "om_890", "oc_p2p1", "p2p", "image",
                "{\"image_key\":\"img_v3_xxx\"}", List.of());
        assertTrue(imageMsg.isPresent());
        assertEquals(ChannelChatScopeEnum.DM, imageMsg.get().getChatScope());
        assertTrue(imageMsg.get().isUnsupportedMessageType());
        assertEquals("ou_123", imageMsg.get().resolveBindingChatId());
        assertEquals("oc_p2p1", imageMsg.get().getExternalChatId());

        // 过滤机器人自身发出的消息防回环
        Optional<ChannelInboundMessageDTO> botSelf = FeishuWsGateway.buildInboundFromEventFields(
                objectMapper, "cli_abc", "evt_2", "app", "ou_bot", null,
                "om_889", "oc_grp1", "group", "text", "{\"text\":\"hi\"}", List.of());
        assertTrue(botSelf.isEmpty());
    }

    @Test
    void shouldNotStartWhenDisabledInProperties() {
        WebAgentProperties props = new WebAgentProperties();
        props.getChannel().getFeishu().setEnabled(false);

        FeishuBotHttpClient httpClient = Mockito.mock(FeishuBotHttpClient.class);
        ChannelIngressService ingressService = Mockito.mock(ChannelIngressService.class);
        ExecutorService executor = Mockito.mock(ExecutorService.class);

        FeishuWsGateway gateway = new FeishuWsGateway(props, httpClient, ingressService, objectMapper, executor);
        gateway.start();

        assertFalse(gateway.isRunning());
        Mockito.verifyNoInteractions(httpClient, ingressService, executor);
        gateway.stop();
    }

    @Test
    void shouldNormalizeFeishuSdkDomainProperly() {
        assertEquals("https://open.feishu.cn",
                FeishuBotHttpClient.resolveSdkDomain("https://open.feishu.cn/open-apis"));
        assertEquals("https://open.feishu.cn",
                FeishuBotHttpClient.resolveSdkDomain("https://open.feishu.cn/open-apis/"));
        assertEquals("https://open.larksuite.com",
                FeishuBotHttpClient.resolveSdkDomain("https://open.larksuite.com/open-apis"));
        assertEquals("https://open.feishu.cn",
                FeishuBotHttpClient.resolveSdkDomain(""));
    }
}
