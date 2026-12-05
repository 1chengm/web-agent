package com.mcc.webagent.channel.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.rpc.http.QqBotHttpClient;
import com.mcc.webagent.service.ChannelIngressService;
import lombok.RequiredArgsConstructor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * QQ 开放平台机器人 WebSocket Gateway 入站网关（与 {@code controller} 同级，零公网 Webhook 暴露）：
 * <ul>
 *   <li>完整实现官方 Gateway 状态机：{@code OP 10 Hello} → {@code OP 2 Identify (intents = 1 << 25)} / {@code OP 6 Resume}
 *       → 周期 {@code OP 1 Heartbeat} → {@code OP 0 Dispatch}（{@code C2C_MESSAGE_CREATE} / {@code GROUP_AT_MESSAGE_CREATE}）
 *       → {@code OP 7 Reconnect} / {@code OP 9 Invalid Session}；</li>
 *   <li>断连或异常时自动清理心跳并执行 2s → 4s → 8s → 最大 30s 指数退避重连；</li>
 *   <li>所有消息业务处理异步派发至 {@code channelExecutor}，绝不阻塞 OkHttp WebSocket 回调线程。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Component
@RequiredArgsConstructor
public class QqBotGatewayClient implements SmartLifecycle {

    private static final Logger logger = LoggerFactory.getLogger(QqBotGatewayClient.class);

    static final int OP_DISPATCH = 0;
    static final int OP_HEARTBEAT = 1;
    static final int OP_IDENTIFY = 2;
    static final int OP_RESUME = 6;
    static final int OP_RECONNECT = 7;
    static final int OP_INVALID_SESSION = 9;
    static final int OP_HELLO = 10;
    static final int OP_HEARTBEAT_ACK = 11;

    static final int INTENT_GROUP_AND_C2C = 1 << 25;

    private static final String EVENT_READY = "READY";
    private static final String EVENT_RESUMED = "RESUMED";
    private static final String EVENT_C2C_MESSAGE_CREATE = "C2C_MESSAGE_CREATE";
    private static final String EVENT_GROUP_AT_MESSAGE_CREATE = "GROUP_AT_MESSAGE_CREATE";
    private static final String TOKEN_PREFIX = "QQBot ";
    private static final long DEFAULT_HEARTBEAT_INTERVAL_MS = 30_000L;
    private static final long INITIAL_BACKOFF_SECONDS = 2L;
    private static final long MAX_BACKOFF_SECONDS = 30L;
    private static final int WS_NORMAL_CLOSURE = 1000;
    private static final int LIFECYCLE_PHASE = Integer.MAX_VALUE - 100;

    private final WebAgentProperties properties;

    private final QqBotHttpClient qqBotHttpClient;

    private final ChannelIngressService channelIngressService;

    @Qualifier("externalOkHttpClient")
    private final OkHttpClient okHttpClient;

    @Qualifier("jackson2ObjectMapper")
    private final ObjectMapper objectMapper;

    @Qualifier("channelExecutor")
    private final ExecutorService channelExecutor;

    @Qualifier("channelHeartbeatScheduler")
    private final ScheduledExecutorService heartbeatScheduler;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger reconnectAttempt = new AtomicInteger(0);
    private final AtomicReference<WebSocket> activeWebSocket = new AtomicReference<>();
    private final AtomicReference<ScheduledFuture<?>> heartbeatTaskRef = new AtomicReference<>();
    private final AtomicReference<ScheduledFuture<?>> reconnectTaskRef = new AtomicReference<>();

    private volatile String sessionId;
    private volatile Long lastSeq;
    private volatile boolean resumeNextConnect;
    private volatile String currentAccessToken;

    @Override
    public void start() {
        WebAgentProperties.Channel.QqBot cfg = properties.getChannel().getQqBot();
        if (cfg == null
                || !cfg.isEnabled()
                || !StringUtils.hasText(cfg.getAppId())
                || !StringUtils.hasText(cfg.getClientSecret())) {
            logger.debug("QQ 机器人 WebSocket Gateway 未启用或凭据不完整，跳过启动");
            return;
        }
        if (!running.compareAndSet(false, true)) {
            return;
        }
        resumeNextConnect = false;
        reconnectAttempt.set(0);
        scheduleConnect(0L);
    }

    @Override
    public void stop() {
        running.set(false);
        cancelFuture(reconnectTaskRef);
        cancelFuture(heartbeatTaskRef);
        WebSocket ws = activeWebSocket.getAndSet(null);
        if (ws != null) {
            try {
                ws.close(WS_NORMAL_CLOSURE, "shutdown");
            } catch (Throwable t) {
                logger.warn("关闭 QQ WebSocket 连接异常：{}", t.getMessage());
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public int getPhase() {
        return LIFECYCLE_PHASE;
    }

    private void scheduleConnect(long delaySeconds) {
        if (!running.get()) {
            return;
        }
        cancelFuture(reconnectTaskRef);
        try {
            ScheduledFuture<?> future = heartbeatScheduler.schedule(this::openConnection, delaySeconds, TimeUnit.SECONDS);
            reconnectTaskRef.set(future);
        } catch (RejectedExecutionException e) {
            logger.warn("调度 QQ Gateway 重连任务被拒绝：{}", e.getMessage());
        }
    }

    private void openConnection() {
        if (!running.get()) {
            return;
        }
        try {
            // 先换取 Gateway 地址（内部若遇 401 会刷新 access_token），再取最新有效令牌避免 Identify 使用旧令牌
            String gatewayUrl = qqBotHttpClient.getGatewayUrl();
            this.currentAccessToken = qqBotHttpClient.getAppAccessToken();

            Request request = new Request.Builder()
                    .url(gatewayUrl)
                    .build();

            logger.info("正在连接 QQ 开放平台 WebSocket Gateway：url={}, resume={}", gatewayUrl, resumeNextConnect);
            WebSocket ws = okHttpClient.newWebSocket(request, new GatewaySocketListener());
            WebSocket previous = activeWebSocket.getAndSet(ws);
            if (previous != null && previous != ws) {
                try {
                    previous.close(WS_NORMAL_CLOSURE, "replaced");
                } catch (Throwable ignored) {
                    // 忽略旧连接关闭异常
                }
            }
        } catch (Throwable t) {
            logger.warn("连接 QQ Gateway 失败，准备退避重连：{}", t.getMessage());
            scheduleReconnectWithBackoff(false);
        }
    }

    /**
     * 处理单帧 QQ Gateway 下行 JSON 负载（包内可见便于单测直接验证完整 OP 状态机）。
     */
    void handleGatewayFrame(WebSocket webSocket, String text) {
        if (!StringUtils.hasText(text)) {
            return;
        }
        try {
            JsonNode root = objectMapper.readTree(text);
            int op = root.path("op").asInt(-1);
            if (root.has("s") && !root.get("s").isNull()) {
                this.lastSeq = root.get("s").asLong();
            }
            switch (op) {
                case OP_HELLO -> handleHello(webSocket, root.path("d"));
                case OP_DISPATCH -> handleDispatch(root, text);
                case OP_HEARTBEAT -> sendHeartbeat(webSocket);
                case OP_HEARTBEAT_ACK -> logger.trace("收到 QQ Gateway OP 11 Heartbeat ACK");
                case OP_RECONNECT -> {
                    logger.info("收到 QQ Gateway OP 7 Reconnect，准备断点 Resume 重连");
                    triggerReconnect(webSocket, true, false);
                }
                case OP_INVALID_SESSION -> {
                    boolean resumable = root.path("d").asBoolean(false);
                    logger.warn("收到 QQ Gateway OP 9 Invalid Session，resumable={}", resumable);
                    if (!resumable) {
                        this.sessionId = null;
                        this.lastSeq = null;
                    }
                    triggerReconnect(webSocket, resumable, true);
                }
                default -> logger.debug("忽略未处理的 QQ Gateway op={}", op);
            }
        } catch (Exception e) {
            logger.warn("解析 QQ Gateway 下行帧失败：{}", e.getMessage());
        }
    }

    private void handleHello(WebSocket webSocket, JsonNode data) {
        long intervalMs = data != null ? data.path("heartbeat_interval").asLong(DEFAULT_HEARTBEAT_INTERVAL_MS)
                : DEFAULT_HEARTBEAT_INTERVAL_MS;
        if (intervalMs < 5_000L) {
            intervalMs = DEFAULT_HEARTBEAT_INTERVAL_MS;
        }
        startHeartbeatLoop(webSocket, intervalMs);

        String token = StringUtils.hasText(this.currentAccessToken)
                ? this.currentAccessToken
                : qqBotHttpClient.getAppAccessToken();
        if (this.resumeNextConnect && StringUtils.hasText(this.sessionId) && this.lastSeq != null) {
            String resumeJson = buildResumeJson(objectMapper, token, this.sessionId, this.lastSeq);
            webSocket.send(resumeJson);
        } else {
            String identifyJson = buildIdentifyJson(objectMapper, token);
            webSocket.send(identifyJson);
        }
    }

    private void handleDispatch(JsonNode root, String rawJson) {
        String eventType = root.path("t").asText("");
        if (EVENT_READY.equals(eventType)) {
            String sid = root.path("d").path("session_id").asText("").trim();
            if (StringUtils.hasText(sid)) {
                this.sessionId = sid;
            }
            this.resumeNextConnect = true;
            this.reconnectAttempt.set(0);
            logger.info("QQ Gateway 鉴权 READY 成功，sessionId={}", this.sessionId);
            return;
        }
        if (EVENT_RESUMED.equals(eventType)) {
            this.resumeNextConnect = true;
            this.reconnectAttempt.set(0);
            logger.info("QQ Gateway 会话 RESUMED 成功，sessionId={}", this.sessionId);
            return;
        }

        String appId = properties.getChannel().getQqBot().getAppId();
        Optional<ChannelInboundMessageDTO> inbound = parseDispatchEvent(objectMapper, appId, rawJson);
        inbound.ifPresent(this::dispatchAsync);
    }

    private void dispatchAsync(ChannelInboundMessageDTO inbound) {
        try {
            channelExecutor.submit(() -> {
                try {
                    channelIngressService.handleInbound(inbound);
                } catch (Throwable t) {
                    logger.error("异步处理 QQ 入站消息异常，eventId={}, messageId={}, error={}",
                            inbound.getEventId(), inbound.getMessageId(), t.getMessage(), t);
                }
            });
        } catch (RejectedExecutionException ree) {
            logger.warn("IM 入站分发线程池队列已满，丢弃 QQ 消息，eventId={}, messageId={}",
                    inbound.getEventId(), inbound.getMessageId());
        }
    }

    private void startHeartbeatLoop(WebSocket webSocket, long intervalMs) {
        cancelFuture(heartbeatTaskRef);
        if (!running.get()) {
            return;
        }
        ScheduledFuture<?> task = heartbeatScheduler.scheduleAtFixedRate(
                () -> {
                    if (!running.get() || activeWebSocket.get() != webSocket) {
                        cancelFuture(heartbeatTaskRef);
                        return;
                    }
                    sendHeartbeat(webSocket);
                },
                intervalMs,
                intervalMs,
                TimeUnit.MILLISECONDS);
        heartbeatTaskRef.set(task);
    }

    private void sendHeartbeat(WebSocket webSocket) {
        try {
            webSocket.send(buildHeartbeatJson(objectMapper, this.lastSeq));
        } catch (Throwable t) {
            logger.warn("发送 QQ Gateway 心跳帧失败：{}", t.getMessage());
        }
    }

    private void triggerReconnect(WebSocket webSocket, boolean resume, boolean backoff) {
        cancelFuture(heartbeatTaskRef);
        activeWebSocket.compareAndSet(webSocket, null);
        this.resumeNextConnect = resume && StringUtils.hasText(this.sessionId) && this.lastSeq != null;
        try {
            webSocket.close(WS_NORMAL_CLOSURE, "reconnecting");
        } catch (Throwable ignored) {
            // 忽略关闭异常
        }
        if (backoff) {
            scheduleReconnectWithBackoff(this.resumeNextConnect);
        } else {
            scheduleConnect(INITIAL_BACKOFF_SECONDS);
        }
    }

    private void scheduleReconnectWithBackoff(boolean resume) {
        if (!running.get()) {
            return;
        }
        this.resumeNextConnect = resume && StringUtils.hasText(this.sessionId) && this.lastSeq != null;
        int attempt = reconnectAttempt.getAndIncrement();
        long delaySeconds = computeBackoffSeconds(attempt);
        logger.info("QQ Gateway 将在 {} 秒后执行第 {} 次重连（resume={}）", delaySeconds, attempt + 1, this.resumeNextConnect);
        scheduleConnect(delaySeconds);
    }

    static long computeBackoffSeconds(int attempt) {
        int clamped = Math.max(0, Math.min(attempt, 5));
        long delay = INITIAL_BACKOFF_SECONDS << clamped;
        return Math.min(delay, MAX_BACKOFF_SECONDS);
    }

    private static void cancelFuture(AtomicReference<ScheduledFuture<?>> ref) {
        ScheduledFuture<?> future = ref.getAndSet(null);
        if (future != null) {
            future.cancel(false);
        }
    }

    /**
     * 构造 QQ Gateway {@code OP 2 Identify} 鉴权载荷（严格使用 {@code QQBot <token>} 前缀与 {@code intents = 1 << 25}）。
     */
    public static String buildIdentifyJson(ObjectMapper objectMapper, String accessToken) {
        Map<String, Object> props = new LinkedHashMap<>(3);
        props.put("$os", "linux");
        props.put("$browser", "epsilon-web-agent");
        props.put("$device", "epsilon-web-agent");

        Map<String, Object> d = new LinkedHashMap<>(4);
        d.put("token", TOKEN_PREFIX + (accessToken != null ? accessToken.trim() : ""));
        d.put("intents", INTENT_GROUP_AND_C2C);
        d.put("shard", List.of(0, 1));
        d.put("properties", props);

        Map<String, Object> frame = new LinkedHashMap<>(2);
        frame.put("op", OP_IDENTIFY);
        frame.put("d", d);

        try {
            return objectMapper.writeValueAsString(frame);
        } catch (Exception e) {
            throw new IllegalStateException("序列化 QQ OP 2 Identify 载荷失败", e);
        }
    }

    /**
     * 构造 QQ Gateway {@code OP 6 Resume} 断点续传载荷。
     */
    public static String buildResumeJson(ObjectMapper objectMapper, String accessToken, String sessionId, long lastSeq) {
        Map<String, Object> d = new LinkedHashMap<>(3);
        d.put("token", TOKEN_PREFIX + (accessToken != null ? accessToken.trim() : ""));
        d.put("session_id", sessionId);
        d.put("seq", lastSeq);

        Map<String, Object> frame = new LinkedHashMap<>(2);
        frame.put("op", OP_RESUME);
        frame.put("d", d);

        try {
            return objectMapper.writeValueAsString(frame);
        } catch (Exception e) {
            throw new IllegalStateException("序列化 QQ OP 6 Resume 载荷失败", e);
        }
    }

    /**
     * 构造 QQ Gateway {@code OP 1 Heartbeat} 心跳载荷。
     */
    public static String buildHeartbeatJson(ObjectMapper objectMapper, Long lastSeq) {
        Map<String, Object> frame = new LinkedHashMap<>(2);
        frame.put("op", OP_HEARTBEAT);
        frame.put("d", lastSeq);
        try {
            return objectMapper.writeValueAsString(frame);
        } catch (Exception e) {
            throw new IllegalStateException("序列化 QQ OP 1 Heartbeat 载荷失败", e);
        }
    }

    /**
     * 解析 QQ Gateway {@code OP 0 Dispatch} 事件（支持 {@code C2C_MESSAGE_CREATE} 与 {@code GROUP_AT_MESSAGE_CREATE}）。
     */
    public static Optional<ChannelInboundMessageDTO> parseDispatchEvent(
            ObjectMapper objectMapper,
            String appId,
            String rawJson) {
        if (!StringUtils.hasText(rawJson)) {
            return Optional.empty();
        }
        try {
            JsonNode root = objectMapper.readTree(rawJson);
            if (root == null || root.path("op").asInt(-1) != OP_DISPATCH) {
                return Optional.empty();
            }
            String eventType = root.path("t").asText("");
            JsonNode d = root.path("d");
            if (d == null || d.isMissingNode() || d.isNull()) {
                return Optional.empty();
            }

            String msgId = d.path("id").asText("").trim();
            String eventId = StringUtils.hasText(root.path("id").asText(""))
                    ? root.path("id").asText("").trim()
                    : msgId;
            String content = d.path("content").asText("").trim();
            boolean hasAttachments = d.has("attachments")
                    && d.path("attachments").isArray()
                    && !d.path("attachments").isEmpty();
            boolean unsupportedNonText = !StringUtils.hasText(content) && hasAttachments;
            String rawMsgType = unsupportedNonText ? "attachment" : "text";
            JsonNode author = d.path("author");

            if (EVENT_C2C_MESSAGE_CREATE.equals(eventType)) {
                String userOpenId = firstNonBlank(
                        author.path("user_openid").asText(""),
                        author.path("id").asText(""));
                if (!StringUtils.hasText(userOpenId)) {
                    return Optional.empty();
                }
                String unionOpenId = trimToNull(author.path("union_openid").asText(""));
                String nickname = trimToNull(firstNonBlank(
                        author.path("username").asText(""),
                        author.path("nickname").asText("")));
                return Optional.of(ChannelInboundMessageDTO.builder()
                        .channelType(ChannelTypeEnum.QQ_BOT)
                        .appId(trimToEmpty(appId))
                        .chatScope(ChannelChatScopeEnum.DM)
                        .eventId(eventId)
                        .messageId(msgId)
                        .externalChatId(userOpenId)
                        .externalGroupId("")
                        .externalUserId(userOpenId)
                        .unionId(unionOpenId)
                        .externalNickname(nickname)
                        .textContent(content)
                        .unsupportedMessageType(unsupportedNonText)
                        .rawMessageType(rawMsgType)
                        .build());
            }

            if (EVENT_GROUP_AT_MESSAGE_CREATE.equals(eventType)) {
                String groupOpenId = d.path("group_openid").asText("").trim();
                String memberOpenId = firstNonBlank(
                        author.path("member_openid").asText(""),
                        author.path("id").asText(""));
                if (!StringUtils.hasText(groupOpenId) || !StringUtils.hasText(memberOpenId)) {
                    return Optional.empty();
                }
                String unionOpenId = trimToNull(author.path("union_openid").asText(""));
                String nickname = trimToNull(firstNonBlank(
                        author.path("member_nickname").asText(""),
                        author.path("username").asText(""),
                        author.path("nickname").asText("")));
                return Optional.of(ChannelInboundMessageDTO.builder()
                        .channelType(ChannelTypeEnum.QQ_BOT)
                        .appId(trimToEmpty(appId))
                        .chatScope(ChannelChatScopeEnum.GROUP)
                        .eventId(eventId)
                        .messageId(msgId)
                        .externalChatId(groupOpenId)
                        .externalGroupId(groupOpenId)
                        .externalUserId(memberOpenId)
                        .unionId(unionOpenId)
                        .externalNickname(nickname)
                        .textContent(content)
                        .unsupportedMessageType(unsupportedNonText)
                        .rawMessageType(rawMsgType)
                        .build());
            }
            return Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private final class GatewaySocketListener extends WebSocketListener {

        @Override
        public void onOpen(WebSocket webSocket, Response response) {
            logger.info("QQ Gateway WebSocket TCP/TLS 握手已建立，等待 OP 10 Hello");
        }

        @Override
        public void onMessage(WebSocket webSocket, String text) {
            handleGatewayFrame(webSocket, text);
        }

        @Override
        public void onClosing(WebSocket webSocket, int code, String reason) {
            logger.info("QQ Gateway WebSocket 服务端主动关闭：code={}, reason={}", code, reason);
            webSocket.close(WS_NORMAL_CLOSURE, "ack");
        }

        @Override
        public void onClosed(WebSocket webSocket, int code, String reason) {
            if (!activeWebSocket.compareAndSet(webSocket, null)) {
                return;
            }
            cancelFuture(heartbeatTaskRef);
            if (running.get()) {
                logger.warn("QQ Gateway WebSocket 已断开（code={}, reason={}），触发指数退避重连", code, reason);
                scheduleReconnectWithBackoff(true);
            }
        }

        @Override
        public void onFailure(WebSocket webSocket, Throwable t, Response response) {
            if (!activeWebSocket.compareAndSet(webSocket, null)) {
                return;
            }
            cancelFuture(heartbeatTaskRef);
            if (running.get()) {
                logger.warn("QQ Gateway WebSocket 通信故障：{}，触发指数退避重连",
                        t != null ? t.getMessage() : "unknown");
                scheduleReconnectWithBackoff(true);
            }
        }
    }

    private static String firstNonBlank(String... candidates) {
        if (candidates == null) {
            return "";
        }
        for (String c : candidates) {
            if (StringUtils.hasText(c)) {
                return c.trim();
            }
        }
        return "";
    }

    private static String trimToEmpty(String raw) {
        return raw != null ? raw.trim() : "";
    }

    private static String trimToNull(String raw) {
        return StringUtils.hasText(raw) ? raw.trim() : null;
    }
}
