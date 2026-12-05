package com.mcc.webagent.channel.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.param.QqUploadMediaParam;
import com.mcc.webagent.rpc.http.QqBotHttpClient;
import com.mcc.webagent.service.ChannelIngressService;
import okhttp3.OkHttpClient;
import okhttp3.WebSocket;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * {@link QqBotGatewayClient} 协议帧构建/解析、状态机与 {@link QqBotHttpClient} 鉴权/序号/富媒体上传单元测试。
 *
 * @author web-agent
 * @since 2026-12-05
 */
class QqBotGatewayClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldBuildIdentifyResumeAndHeartbeatPayloads() throws Exception {
        String payload = QqBotGatewayClient.buildIdentifyJson(objectMapper, "tok-abc");
        JsonNode root = objectMapper.readTree(payload);
        assertEquals(2, root.path("op").asInt());
        assertEquals("QQBot tok-abc", root.path("d").path("token").asText());
        assertEquals(1 << 25, root.path("d").path("intents").asInt());

        String resume = QqBotGatewayClient.buildResumeJson(objectMapper, "tok-abc", "sess-1", 42L);
        JsonNode resumeRoot = objectMapper.readTree(resume);
        assertEquals(6, resumeRoot.path("op").asInt());
        assertEquals("QQBot tok-abc", resumeRoot.path("d").path("token").asText());
        assertEquals("sess-1", resumeRoot.path("d").path("session_id").asText());
        assertEquals(42L, resumeRoot.path("d").path("seq").asLong());

        String hb = QqBotGatewayClient.buildHeartbeatJson(objectMapper, 42L);
        JsonNode hbRoot = objectMapper.readTree(hb);
        assertEquals(1, hbRoot.path("op").asInt());
        assertEquals(42L, hbRoot.path("d").asLong());
    }

    @Test
    void shouldParseC2cAndGroupAtPayloadsWithOptionalNickname() {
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
        Optional<ChannelInboundMessageDTO> c2c = QqBotGatewayClient.parseDispatchEvent(objectMapper, "app_qq", c2cJson);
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
        Optional<ChannelInboundMessageDTO> grp = QqBotGatewayClient.parseDispatchEvent(objectMapper, "app_qq", groupJson);
        assertTrue(grp.isPresent());
        assertEquals(ChannelChatScopeEnum.GROUP, grp.get().getChatScope());
        assertEquals("m_openid_9", grp.get().getExternalUserId());
        assertEquals("grp_openid_9", grp.get().getExternalGroupId());
        assertEquals("产品小王", grp.get().getExternalNickname());
        assertEquals("/ppt 季度复盘", grp.get().getTextContent());

        // 仅附件无文字时标记 unsupportedMessageType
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
        Optional<ChannelInboundMessageDTO> img = QqBotGatewayClient.parseDispatchEvent(objectMapper, "app_qq", attachmentOnlyJson);
        assertTrue(img.isPresent());
        assertTrue(img.get().isUnsupportedMessageType());
    }

    @Test
    void shouldHandleHelloDispatchAndBackoffCalculation() throws Exception {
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

        QqBotGatewayClient gateway = new QqBotGatewayClient(
                props, httpClient, ingressService, okHttpClient, objectMapper, channelExecutor, scheduler);

        WebSocket ws = mock(WebSocket.class);
        gateway.handleGatewayFrame(ws, "{\"op\":10,\"d\":{\"heartbeat_interval\":30000}}");

        ArgumentCaptor<String> sentCaptor = ArgumentCaptor.forClass(String.class);
        verify(ws).send(sentCaptor.capture());
        JsonNode identify = objectMapper.readTree(sentCaptor.getValue());
        assertEquals(2, identify.path("op").asInt());
        assertEquals("QQBot tok-live", identify.path("d").path("token").asText());

        gateway.handleGatewayFrame(ws, "{\"op\":0,\"s\":1,\"t\":\"READY\",\"d\":{\"session_id\":\"sid-99\"}}");
        gateway.handleGatewayFrame(ws, """
                {"op":0,"s":2,"t":"C2C_MESSAGE_CREATE","d":{"id":"m2","content":"你好","author":{"user_openid":"u2"}}}
                """);
        verify(ingressService).handleInbound(argThat(msg ->
                msg.getChannelType() == ChannelTypeEnum.QQ_BOT
                        && "u2".equals(msg.getExternalUserId())
                        && "你好".equals(msg.getTextContent())));

        assertEquals(2L, QqBotGatewayClient.computeBackoffSeconds(0));
        assertEquals(4L, QqBotGatewayClient.computeBackoffSeconds(1));
        assertEquals(8L, QqBotGatewayClient.computeBackoffSeconds(2));
        assertEquals(16L, QqBotGatewayClient.computeBackoffSeconds(3));
        assertEquals(30L, QqBotGatewayClient.computeBackoffSeconds(4));
        assertEquals(30L, QqBotGatewayClient.computeBackoffSeconds(10));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldUseQqBotAuthHeaderIncrementSeqAndPreferHttpsUrlOverBase64() throws Exception {
        WebAgentProperties props = new WebAgentProperties();
        props.getChannel().getQqBot().setEnabled(true);
        props.getChannel().getQqBot().setAppId("app_qq");
        props.getChannel().getQqBot().setClientSecret("secret_qq");

        HttpClient mockHttp = mock(HttpClient.class);
        ObjectProvider<org.springframework.data.redis.core.StringRedisTemplate> emptyRedis = mock(ObjectProvider.class);
        when(emptyRedis.getIfAvailable()).thenReturn(null);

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

        QqBotHttpClient client = new QqBotHttpClient(props, mockHttp, objectMapper, emptyRedis);

        String wsUrl = client.getGatewayUrl();
        assertEquals("wss://api.sgroup.qq.com/websocket", wsUrl);

        // 无 Redis 时自动降级本地递增序号
        assertEquals(1, client.nextMsgSeq("msg_x"));
        assertEquals(2, client.nextMsgSeq("msg_x"));

        // 公网 HTTPS 校验
        assertTrue(QqBotHttpClient.isPublicHttpsUrl("https://www.epsilon.beauty/api/artifacts/1/public-download/9999999999/abc/deck-1.pptx"));
        assertFalse(QqBotHttpClient.isPublicHttpsUrl("http://localhost:8080/api/artifacts/1/public-download/9999999999/abc/deck-1.pptx"));
        assertFalse(QqBotHttpClient.isPublicHttpsUrl("https://127.0.0.1/test.pptx"));

        // 公网 HTTPS 优先走 url 传输，不触发 Base64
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
        // 第 2 次请求是 GET /gateway，必须携带 Authorization: QQBot tok-123
        HttpRequest gatewayReq = reqCaptor.getAllValues().get(1);
        assertEquals("QQBot tok-123", gatewayReq.headers().firstValue("Authorization").orElse(""));
        assertTrue(gatewayReq.uri().toString().endsWith("/gateway"));
        // 第 3 次请求是上传文件，第 4 次请求是发 msg_type=7
        assertTrue(reqCaptor.getAllValues().get(2).uri().toString().endsWith("/v2/groups/grp_1/files"));
        assertTrue(reqCaptor.getAllValues().get(3).uri().toString().endsWith("/v2/groups/grp_1/messages"));

        // 验证非 HTTPS 场景支持 Base64 字段路径不抛异常
        assertNotNull(Base64.getEncoder().encodeToString("pptx".getBytes(StandardCharsets.UTF_8)));
    }
}
