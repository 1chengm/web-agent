package com.mcc.webagent.rpc.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.config.WebAgentProperties;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * {@link QqBotHttpClient} 单元测试：验证纯 JVM 内存 AccessToken 缓存与 401 自动失效刷新，
 * 以及有界带过期清理的 {@code msg_seq} 计数器（TTL 10 分钟、优先清理过期条目不误清活跃 key）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
class QqBotHttpClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @SuppressWarnings("unchecked")
    void shouldCacheAccessTokenInJvmAndRefreshOn401() throws Exception {
        WebAgentProperties props = new WebAgentProperties();
        props.getChannel().getQqBot().setAppId("app_1");
        props.getChannel().getQqBot().setClientSecret("sec_1");

        HttpClient mockHttp = mock(HttpClient.class);
        HttpResponse<String> tokenResp1 = mock(HttpResponse.class);
        when(tokenResp1.statusCode()).thenReturn(200);
        when(tokenResp1.body()).thenReturn("{\"access_token\":\"tok-v1\",\"expires_in\":\"7200\"}");

        HttpResponse<String> gateway401 = mock(HttpResponse.class);
        when(gateway401.statusCode()).thenReturn(401);
        when(gateway401.body()).thenReturn("{\"message\":\"token expired\"}");

        HttpResponse<String> tokenResp2 = mock(HttpResponse.class);
        when(tokenResp2.statusCode()).thenReturn(200);
        when(tokenResp2.body()).thenReturn("{\"access_token\":\"tok-v2\",\"expires_in\":7200}");

        HttpResponse<String> gatewayOk = mock(HttpResponse.class);
        when(gatewayOk.statusCode()).thenReturn(200);
        when(gatewayOk.body()).thenReturn("{\"url\":\"wss://api.sgroup.qq.com/websocket\"}");

        when(mockHttp.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(tokenResp1, gateway401, tokenResp2, gatewayOk);

        QqBotHttpClient client = new QqBotHttpClient(props, mockHttp, objectMapper);

        // 连续两次 getAppAccessToken 命中内存缓存，仅发 1 次 HTTP
        assertEquals("tok-v1", client.getAppAccessToken());
        assertEquals("tok-v1", client.getAppAccessToken());
        verify(mockHttp, times(1)).send(any(HttpRequest.class), any());

        // GET /gateway 返回 401 时失效内存缓存、重新换取 tok-v2 并重试成功
        assertEquals("wss://api.sgroup.qq.com/websocket", client.getGatewayUrl());
        assertEquals("tok-v2", client.getAppAccessToken());
        verify(mockHttp, times(4)).send(any(HttpRequest.class), any());
    }

    @Test
    void msgSeqCounterShouldIncrementWithinTtlResetOnExpiryAndEvictExpiredWithoutWipingActive() {
        WebAgentProperties props = new WebAgentProperties();
        HttpClient mockHttp = mock(HttpClient.class);
        QqBotHttpClient client = new QqBotHttpClient(props, mockHttp, objectMapper);

        long t0 = 10_000_000L;
        assertEquals(1, client.nextMsgSeq("msg_a", t0, 3));
        assertEquals(2, client.nextMsgSeq("msg_a", t0 + 1_000L, 3));
        assertEquals(1, client.nextMsgSeq("msg_b", t0, 3));

        // msg_c 较晚写入，仍处于活跃期
        long tActive = t0 + QqBotHttpClient.MSG_SEQ_TTL_MS - 1_000L;
        assertEquals(1, client.nextMsgSeq("msg_c", tActive, 3));
        assertEquals(3, client.localMsgSeqSize());

        // msg_a / msg_b 过期后写入 msg_d → 仅清理过期条目，msg_c 保持连续递增不被误清
        long afterOldExpired = t0 + QqBotHttpClient.MSG_SEQ_TTL_MS + 100L;
        assertEquals(1, client.nextMsgSeq("msg_d", afterOldExpired, 3));
        assertEquals(2, client.nextMsgSeq("msg_c", afterOldExpired, 3), "活跃 msg_c 不应被淘汰清空");
        assertEquals(2, client.localMsgSeqSize());

        // 过期的 msg_a 再次出现时从 1 重新计数
        assertEquals(1, client.nextMsgSeq("msg_a", afterOldExpired, 3));
    }
}
