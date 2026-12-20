package com.mcc.webagent.channel.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.config.ExternalHttpClientConfig;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.param.QqUploadMediaParam;
import com.mcc.webagent.rpc.http.QqBotHttpClient;
import com.mcc.webagent.service.ChannelIngressService;
import okhttp3.OkHttpClient;
import okhttp3.WebSocket;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * {@link QqWsGateway} 状态机（Hello/Identify/Resume/Heartbeat/Dispatch/Reconnect/InvalidSession）、
 * 退避计算及 {@link QqBotHttpClient} 鉴权/富媒体上传回归单元测试。
 *
 * @author web-agent
 * @since 2026-12-06
 */
class QqWsGatewayTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldParseC2cGroupAtAndAttachmentOnlyDispatchEvents() throws Exception {
        String c2cJson = """
                {
                  "op": 0, "s": 12, "t": "C2C_MESSAGE_CREATE",
                  "d": {
                    "id": "msg_c2c_1",
                    "content": " /web 做一个咖啡店官网 ",
                    "author": { "user_openid": "u_openid_1", "union_openid": "un_1" }
                  }
                }
                """;
        Optional<ChannelInboundMessageDTO> c2c = QqWsGateway.parseDispatchEvent("app_qq", objectMapper.readTree(c2cJson));
        assertTrue(c2c.isPresent());
        assertEquals(ChannelTypeEnum.QQ_BOT, c2c.get().getChannelType());
        assertEquals(ChannelChatScopeEnum.DM, c2c.get().getChatScope());
        assertEquals("u_openid_1", c2c.get().getExternalUserId());
        assertEquals("", c2c.get().getExternalGroupId());
        assertEquals("/web 做一个咖啡店官网", c2c.get().getTextContent());
        assertFalse(c2c.get().isUnsupportedMessageType());

        String groupJson = """
                {
                  "op": 0, "s": 13, "t": "GROUP_AT_MESSAGE_CREATE",
                  "d": {
                    "id": "msg_grp_1",
                    "group_openid": "grp_openid_9",
                    "content": " /ppt 季度复盘",
                    "author": { "member_openid": "m_openid_9", "member_nickname": "产品小王" }
                  }
                }
                """;
        Optional<ChannelInboundMessageDTO> grp = QqWsGateway.parseDispatchEvent("app_qq", objectMapper.readTree(groupJson));
        assertTrue(grp.isPresent());
        assertEquals(ChannelChatScopeEnum.GROUP, grp.get().getChatScope());
        assertEquals("m_openid_9", grp.get().getExternalUserId());
        assertEquals("grp_openid_9", grp.get().getExternalGroupId());
        assertEquals("产品小王", grp.get().getExternalNickname());
        assertEquals("/ppt 季度复盘", grp.get().getTextContent());

        String attachmentOnlyJson = """
                {
                  "op": 0, "s": 14, "t": "C2C_MESSAGE_CREATE",
                  "d": {
                    "id": "msg_img_1",
                    "content": "",
                    "attachments": [{"content_type": "image/png"}],
                    "author": { "user_openid": "u_openid_1" }
                  }
                }
                """;
        Optional<ChannelInboundMessageDTO> img = QqWsGateway.parseDispatchEvent("app_qq", objectMapper.readTree(attachmentOnlyJson));
        assertTrue(img.isPresent());
        assertTrue(img.get().isUnsupportedMessageType());

        String refSceneJson = """
                {
                  "op": 0,
                  "t": "C2C_MESSAGE_CREATE",
                  "id": "ev_ref_1",
                  "d": {
                    "id": "m_ref_1",
                    "content": "分析一下",
                    "author": { "user_openid": "u_1" },
                    "message_scene": { "ext": ["msg_idx=idx_102", "ref_msg_idx=idx_101"] }
                  }
                }
                """;
        Optional<ChannelInboundMessageDTO> refMsg = QqWsGateway.parseDispatchEvent("app_qq", objectMapper.readTree(refSceneJson));
        assertTrue(refMsg.isPresent());
        assertEquals("idx_102", refMsg.get().getMessageRefKey());
        assertEquals("idx_101", refMsg.get().getQuotedMessageRefKey());
    }

    @Test
    void shouldRunFullGatewayStateMachineIdentifyHeartbeatResumeAndBackoff() throws Exception {
        WebAgentProperties props = new WebAgentProperties();
        props.getChannel().getQqBot().setAppId("app_qq");
        props.getChannel().getQqBot().setClientSecret("sec_qq");

        QqBotHttpClient httpClient = mock(QqBotHttpClient.class);
        when(httpClient.getAppAccessToken()).thenReturn("tok-live");
        ChannelIngressService ingressService = mock(ChannelIngressService.class);
        OkHttpClient okHttpClient = mock(OkHttpClient.class);
        ExecutorService channelExecutor = mock(ExecutorService.class);
        doAnswer(inv -> {
            ((Runnable) inv.getArgument(0)).run();
            return null;
        }).when(channelExecutor).submit(any(Runnable.class));
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);

        QqWsGateway gateway = new QqWsGateway(
                props, httpClient, ingressService, okHttpClient, channelExecutor, scheduler);

        // 禁用态 start 不应启动
        props.getChannel().getQqBot().setEnabled(false);
        gateway.start();
        assertFalse(gateway.isRunning());

        // 1. OP 10 Hello → 发送 OP 2 Identify (QQBot <token>, intents = 1 << 25)
        WebSocket ws1 = mock(WebSocket.class);
        gateway.handleGatewayFrame(ws1, "{\"op\":10,\"d\":{\"heartbeat_interval\":30000}}");

        ArgumentCaptor<String> sent1 = ArgumentCaptor.forClass(String.class);
        verify(ws1).send(sent1.capture());
        JsonNode identify = objectMapper.readTree(sent1.getValue());
        assertEquals(QqWsGateway.OP_IDENTIFY, identify.path("op").asInt());
        assertEquals("QQBot tok-live", identify.path("d").path("token").asText());
        assertEquals(QqWsGateway.INTENT_GROUP_AND_C2C, identify.path("d").path("intents").asInt());

        // 2. OP 1 Heartbeat 在收到 seq 前 d 为 null（验证 null-safe 序列化）
        clearInvocations(ws1);
        gateway.handleGatewayFrame(ws1, "{\"op\":1}");
        verify(ws1).send(argThat((String s) -> s != null && s.contains("\"op\":1") && s.contains("\"d\":null")));

        // 3. OP 0 READY + C2C_MESSAGE_CREATE → 派发入站并记录 sessionId/lastSeq
        gateway.handleGatewayFrame(ws1, "{\"op\":0,\"s\":1,\"t\":\"READY\",\"d\":{\"session_id\":\"sid-99\"}}");
        gateway.handleGatewayFrame(ws1, """
                {"op":0,"s":2,"t":"C2C_MESSAGE_CREATE","d":{"id":"m2","content":"你好","author":{"user_openid":"u2"}}}
                """);
        verify(ingressService).handleInbound(argThat(msg ->
                msg.getChannelType() == ChannelTypeEnum.QQ_BOT
                        && "u2".equals(msg.getExternalUserId())
                        && "你好".equals(msg.getTextContent())));

        // 4. OP 7 Reconnect 后新连接收到 OP 10 Hello → 发送 OP 6 Resume (sid-99, seq=2)
        gateway.handleGatewayFrame(ws1, "{\"op\":7}");
        verify(ws1).close(eq(1000), anyString());

        WebSocket ws2 = mock(WebSocket.class);
        gateway.handleGatewayFrame(ws2, "{\"op\":10,\"d\":{\"heartbeat_interval\":30000}}");
        ArgumentCaptor<String> sent2 = ArgumentCaptor.forClass(String.class);
        verify(ws2).send(sent2.capture());
        JsonNode resume = objectMapper.readTree(sent2.getValue());
        assertEquals(QqWsGateway.OP_RESUME, resume.path("op").asInt());
        assertEquals("sid-99", resume.path("d").path("session_id").asText());
        assertEquals(2L, resume.path("d").path("seq").asLong());

        // 5. OP 9 Invalid Session (resumable=false) 清除 sessionId → 下次 Hello 回到 Identify
        gateway.handleGatewayFrame(ws2, "{\"op\":9,\"d\":false}");
        WebSocket ws3 = mock(WebSocket.class);
        gateway.handleGatewayFrame(ws3, "{\"op\":10,\"d\":{\"heartbeat_interval\":30000}}");
        verify(ws3).send(argThat((String s) -> s != null && s.contains("\"op\":2")));

        // 6. 退避时间：2 -> 4 -> 8 -> 16 -> 30 -> 30
        assertEquals(2L, QqWsGateway.computeBackoffSeconds(0));
        assertEquals(4L, QqWsGateway.computeBackoffSeconds(1));
        assertEquals(8L, QqWsGateway.computeBackoffSeconds(2));
        assertEquals(16L, QqWsGateway.computeBackoffSeconds(3));
        assertEquals(30L, QqWsGateway.computeBackoffSeconds(4));
        assertEquals(30L, QqWsGateway.computeBackoffSeconds(10));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldUseQqBotAuthHeaderAndPreferHttpsUrlForMediaUpload() throws Exception {
        WebAgentProperties props = new WebAgentProperties();
        props.getChannel().getQqBot().setEnabled(true);
        props.getChannel().getQqBot().setAppId("app_qq");
        props.getChannel().getQqBot().setClientSecret("secret_qq");

        HttpClient mockHttp = mock(HttpClient.class);

        HttpResponse<String> tokenResp = mock(HttpResponse.class);
        when(tokenResp.statusCode()).thenReturn(200);
        when(tokenResp.body()).thenReturn("{\"access_token\":\"tok-123\",\"expires_in\":\"7200\"}");

        HttpResponse<String> gatewayResp = mock(HttpResponse.class);
        when(gatewayResp.statusCode()).thenReturn(200);
        when(gatewayResp.body()).thenReturn("{\"url\":\"wss://api.sgroup.qq.com/websocket\"}");

        HttpResponse<String> uploadResp = mock(HttpResponse.class);
        when(uploadResp.statusCode()).thenReturn(200);
        when(uploadResp.body()).thenReturn("{\"file_info\":\"fi_abc\"}");

        HttpResponse<String> sendResp = mock(HttpResponse.class);
        when(sendResp.statusCode()).thenReturn(200);
        when(sendResp.body()).thenReturn("{\"id\":\"out_1\"}");

        when(mockHttp.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(tokenResp, gatewayResp, uploadResp, sendResp);

        QqBotHttpClient client = new QqBotHttpClient(
                props,
                mockHttp,
                ExternalHttpClientConfig.buildRetryTemplate(
                        "test-qq-ws", 2L, java.time.Duration.ofMillis(1), 1.0, java.time.Duration.ZERO, java.time.Duration.ofMillis(5)));
        assertEquals("wss://api.sgroup.qq.com/websocket", client.getGatewayUrl());

        String outId = client.uploadAndSendFile(QqUploadMediaParam.builder()
                .chatScope(ChannelChatScopeEnum.GROUP)
                .targetId("grp_1")
                .msgId("msg_g1")
                .filename("deck-42.pptx")
                .publicSignedUrl("https://www.epsilon.beauty/api/artifacts/42/public-download/9999999999/xyz/deck-42.pptx")
                .fileBytes("dummy".getBytes(StandardCharsets.UTF_8))
                .build());
        assertEquals("out_1", outId);

        ArgumentCaptor<HttpRequest> reqCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(mockHttp, times(4)).send(reqCaptor.capture(), any());
        assertEquals("QQBot tok-123", reqCaptor.getAllValues().get(1).headers().firstValue("Authorization").orElse(""));
        assertTrue(reqCaptor.getAllValues().get(2).uri().toString().endsWith("/v2/groups/grp_1/files"));
        assertTrue(reqCaptor.getAllValues().get(3).uri().toString().endsWith("/v2/groups/grp_1/messages"));
    }
}
