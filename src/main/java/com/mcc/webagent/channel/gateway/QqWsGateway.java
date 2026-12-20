package com.mcc.webagent.channel.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.util.JsonUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.ChannelInboundAttachmentDTO;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.rpc.http.QqBotHttpClient;
import com.mcc.webagent.service.ChannelIngressService;
import lombok.RequiredArgsConstructor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.springframework.beans.factory.annotation.Qualifier;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * QQ 开放平台机器人 WebSocket Gateway 入站网关：
 * 实现官方 OP 状态机（Hello → Identify/Resume → Heartbeat → Dispatch → Reconnect/InvalidSession），
 * 断连采用 2s → 4s → 8s → 最大 30s 指数退避重连，消息统一异步派发至 {@code channelExecutor}。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Component
@RequiredArgsConstructor
public class QqWsGateway extends AbstractChannelWsGateway {

    static final int OP_DISPATCH = 0;
    static final int OP_HEARTBEAT = 1;
    static final int OP_IDENTIFY = 2;
    static final int OP_RESUME = 6;
    static final int OP_RECONNECT = 7;
    static final int OP_INVALID_SESSION = 9;
    static final int OP_HELLO = 10;
    static final int OP_HEARTBEAT_ACK = 11;
    static final int INTENT_GROUP_AND_C2C = 1 << 25;

    private static final String TOKEN_PREFIX = "QQBot ";
    private static final long DEFAULT_HEARTBEAT_INTERVAL_MS = 30_000L;
    private static final long INITIAL_BACKOFF_SECONDS = 2L;
    private static final long MAX_BACKOFF_SECONDS = 30L;
    private static final int WS_NORMAL_CLOSURE = 1000;

    private final WebAgentProperties properties;
    private final QqBotHttpClient qqBotHttpClient;
    private final ChannelIngressService channelIngressService;

    @Qualifier("externalOkHttpClient")
    private final OkHttpClient okHttpClient;

    @Qualifier("channelExecutor")
    private final ExecutorService channelExecutor;

    @Qualifier("channelHeartbeatScheduler")
    private final ScheduledExecutorService heartbeatScheduler;

    private final AtomicInteger reconnectAttempt = new AtomicInteger(0);
    private final AtomicReference<WebSocket> activeWebSocket = new AtomicReference<>();
    private final AtomicReference<ScheduledFuture<?>> heartbeatTaskRef = new AtomicReference<>();
    private final AtomicReference<ScheduledFuture<?>> reconnectTaskRef = new AtomicReference<>();

    private volatile String sessionId;
    private volatile Long lastSeq;
    private volatile boolean resumeNextConnect;
    private volatile String currentAccessToken;

    @Override protected String gatewayName() { return "QQ"; }
    @Override protected ChannelIngressService ingressService() { return channelIngressService; }
    @Override protected ExecutorService channelExecutor() { return channelExecutor; }

    @Override
    protected boolean isConfigured() {
        return properties.getChannel().isChannelEnabled(ChannelTypeEnum.QQ_BOT);
    }

    @Override
    protected void doStart() {
        resumeNextConnect = false;
        reconnectAttempt.set(0);
        try {
            reconnectTaskRef.set(heartbeatScheduler.schedule(this::openConnection, 0L, TimeUnit.SECONDS));
        } catch (RejectedExecutionException e) {
            logger.warn("调度 QQ Gateway 首次连接被拒绝：{}", e.getMessage());
        }
    }

    @Override
    protected void doStop() {
        cancelFuture(reconnectTaskRef);
        cancelFuture(heartbeatTaskRef);
        closeQuietly(activeWebSocket.getAndSet(null), "shutdown");
    }

    private void openConnection() {
        if (!running.get()) {
            return;
        }
        try {
            String gatewayUrl = qqBotHttpClient.getGatewayUrl();
            this.currentAccessToken = qqBotHttpClient.getAppAccessToken();
            logger.info("连接 QQ WebSocket Gateway：url={}, resume={}", gatewayUrl, resumeNextConnect);
            WebSocket ws = okHttpClient.newWebSocket(new Request.Builder().url(gatewayUrl).build(), new GatewaySocketListener());
            WebSocket prev = activeWebSocket.getAndSet(ws);
            if (prev != null && prev != ws) {
                closeQuietly(prev, "replaced");
            }
        } catch (Throwable t) {
            logger.warn("连接 QQ Gateway 失败，准备退避重连：{}", t.getMessage());
            scheduleReconnect(false);
        }
    }

    void handleGatewayFrame(WebSocket ws, String text) {
        if (!StringUtils.hasText(text)) {
            return;
        }
        try {
            JsonNode root = JsonUtils.readTree(text);
            int op = root.path("op").asInt(-1);
            if (root.has("s") && !root.get("s").isNull()) {
                this.lastSeq = root.get("s").asLong();
            }
            switch (op) {
                case OP_HELLO -> handleHello(ws, root.path("d"));
                case OP_DISPATCH -> handleDispatch(root);
                case OP_HEARTBEAT -> sendOp(ws, OP_HEARTBEAT, this.lastSeq);
                case OP_HEARTBEAT_ACK -> logger.trace("收到 QQ Gateway OP 11 Heartbeat ACK");
                case OP_RECONNECT -> {
                    activeWebSocket.compareAndSet(ws, null);
                    closeQuietly(ws, "reconnecting");
                    scheduleReconnect(true);
                }
                case OP_INVALID_SESSION -> {
                    boolean resumable = root.path("d").asBoolean(false);
                    if (!resumable) {
                        this.sessionId = null;
                        this.lastSeq = null;
                    }
                    activeWebSocket.compareAndSet(ws, null);
                    closeQuietly(ws, "invalid_session");
                    scheduleReconnect(resumable);
                }
                default -> logger.debug("忽略未处理的 QQ Gateway op={}", op);
            }
        } catch (Exception e) {
            logger.warn("解析 QQ Gateway 下行帧失败：{}", e.getMessage());
        }
    }

    private void handleHello(WebSocket ws, JsonNode data) {
        long intervalMs = data != null ? data.path("heartbeat_interval").asLong(DEFAULT_HEARTBEAT_INTERVAL_MS) : DEFAULT_HEARTBEAT_INTERVAL_MS;
        startHeartbeatLoop(ws, intervalMs < 5_000L ? DEFAULT_HEARTBEAT_INTERVAL_MS : intervalMs);

        String token = TOKEN_PREFIX + (StringUtils.hasText(this.currentAccessToken)
                ? this.currentAccessToken.trim() : qqBotHttpClient.getAppAccessToken().trim());
        if (this.resumeNextConnect && StringUtils.hasText(this.sessionId) && this.lastSeq != null) {
            sendOp(ws, OP_RESUME, Map.of("token", token, "session_id", this.sessionId, "seq", this.lastSeq));
        } else {
            sendOp(ws, OP_IDENTIFY, Map.of(
                    "token", token, "intents", INTENT_GROUP_AND_C2C, "shard", List.of(0, 1),
                    "properties", Map.of("$os", "linux", "$browser", "epsilon-web-agent", "$device", "epsilon-web-agent")));
        }
    }

    private void handleDispatch(JsonNode root) {
        String eventType = root.path("t").asText("");
        if ("READY".equals(eventType) || "RESUMED".equals(eventType)) {
            if ("READY".equals(eventType)) {
                String sid = root.path("d").path("session_id").asText("").trim();
                if (StringUtils.hasText(sid)) {
                    this.sessionId = sid;
                }
            }
            this.resumeNextConnect = true;
            this.reconnectAttempt.set(0);
            logger.info("QQ Gateway {} 成功：sessionId={}", eventType, this.sessionId);
            return;
        }
        parseDispatchEvent(properties.getChannel().getQqBot().getAppId(), root).ifPresent(this::dispatchAsync);
    }

    private void sendOp(WebSocket ws, int op, Object data) {
        try {
            Map<String, Object> frame = new LinkedHashMap<>(2);
            frame.put("op", op);
            frame.put("d", data);
            ws.send(JsonUtils.toJson(frame));
        } catch (Throwable t) {
            logger.warn("发送 QQ Gateway op={} 帧失败：{}", op, t.getMessage());
        }
    }

    private void startHeartbeatLoop(WebSocket ws, long intervalMs) {
        cancelFuture(heartbeatTaskRef);
        if (!running.get()) {
            return;
        }
        heartbeatTaskRef.set(heartbeatScheduler.scheduleAtFixedRate(() -> {
            if (!running.get() || activeWebSocket.get() != ws) {
                cancelFuture(heartbeatTaskRef);
                return;
            }
            sendOp(ws, OP_HEARTBEAT, this.lastSeq);
        }, intervalMs, intervalMs, TimeUnit.MILLISECONDS));
    }

    private void scheduleReconnect(boolean resume) {
        cancelFuture(heartbeatTaskRef);
        cancelFuture(reconnectTaskRef);
        this.resumeNextConnect = resume && StringUtils.hasText(this.sessionId) && this.lastSeq != null;
        if (!running.get()) {
            return;
        }
        int attempt = reconnectAttempt.getAndIncrement();
        long delaySeconds = computeBackoffSeconds(attempt);
        logger.info("QQ Gateway 将在 {}s 后执行第 {} 次重连（resume={}）", delaySeconds, attempt + 1, this.resumeNextConnect);
        try {
            reconnectTaskRef.set(heartbeatScheduler.schedule(this::openConnection, delaySeconds, TimeUnit.SECONDS));
        } catch (RejectedExecutionException e) {
            logger.warn("调度 QQ Gateway 重连被拒绝：{}", e.getMessage());
        }
    }

    static long computeBackoffSeconds(int attempt) {
        return Math.min(INITIAL_BACKOFF_SECONDS << Math.max(0, Math.min(attempt, 5)), MAX_BACKOFF_SECONDS);
    }

    static Optional<ChannelInboundMessageDTO> parseDispatchEvent(String appId, JsonNode root) {
        if (root == null || root.path("op").asInt(-1) != OP_DISPATCH) {
            return Optional.empty();
        }
        String eventType = root.path("t").asText("");
        boolean isGroup = "GROUP_AT_MESSAGE_CREATE".equals(eventType);
        if (!isGroup && !"C2C_MESSAGE_CREATE".equals(eventType)) {
            return Optional.empty();
        }
        JsonNode d = root.path("d");
        JsonNode author = d.path("author");
        String userId = firstNonBlank(author.path(isGroup ? "member_openid" : "user_openid").asText(""), author.path("id").asText(""));
        String groupId = isGroup ? d.path("group_openid").asText("").trim() : "";
        if (d.isMissingNode() || d.isNull() || userId.isEmpty() || (isGroup && groupId.isEmpty())) {
            return Optional.empty();
        }

        String msgId = d.path("id").asText("").trim();
        String content = d.path("content").asText("").trim();
        List<ChannelInboundAttachmentDTO> attachments = parseQqAttachments(d.path("attachments"));
        boolean hasRawAttachments = d.path("attachments").isArray() && !d.path("attachments").isEmpty();
        boolean unsupported = content.isEmpty() && attachments.isEmpty() && hasRawAttachments;
        String nickname = firstNonBlank(
                isGroup ? author.path("member_nickname").asText("") : "",
                author.path("username").asText(""), author.path("nickname").asText(""));
        String unionId = author.path("union_openid").asText("").trim();
        JsonNode sceneExt = d.path("message_scene").path("ext");
        String msgIdx = extractSceneExtValue(sceneExt, "msg_idx");
        String refMsgIdx = extractSceneExtValue(sceneExt, "ref_msg_idx");

        return Optional.of(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.QQ_BOT)
                .appId(appId != null ? appId.trim() : "")
                .chatScope(isGroup ? ChannelChatScopeEnum.GROUP : ChannelChatScopeEnum.DM)
                .eventId(firstNonBlank(root.path("id").asText(""), msgId))
                .messageId(msgId)
                .externalChatId(isGroup ? groupId : userId)
                .externalGroupId(groupId)
                .externalUserId(userId)
                .unionId(unionId.isEmpty() ? null : unionId)
                .externalNickname(nickname.isEmpty() ? null : nickname)
                .textContent(content)
                .unsupportedMessageType(unsupported)
                .rawMessageType(!attachments.isEmpty() ? "attachment" : (unsupported ? "attachment" : "text"))
                .attachments(attachments)
                .messageRefKey(msgIdx)
                .quotedMessageRefKey(refMsgIdx)
                .build());
    }

    private static String extractSceneExtValue(JsonNode extArray, String key) {
        if (!extArray.isArray()) {
            return null;
        }
        String prefix = key + "=";
        for (JsonNode node : extArray) {
            String item = node.asText("").trim();
            if (item.startsWith(prefix) && item.length() > prefix.length()) {
                return item.substring(prefix.length()).trim();
            }
        }
        return null;
    }

    private static List<ChannelInboundAttachmentDTO> parseQqAttachments(JsonNode arr) {
        if (arr == null || !arr.isArray() || arr.isEmpty()) {
            return List.of();
        }
        List<ChannelInboundAttachmentDTO> list = new java.util.ArrayList<>(arr.size());
        for (JsonNode item : arr) {
            if (item == null || !item.isObject()) {
                continue;
            }
            String url = item.path("url").asText("").trim();
            if (url.isEmpty()) {
                continue;
            }
            if (url.startsWith("//")) {
                url = "https:" + url;
            }
            String contentType = item.path("content_type").asText("").trim();
            String filename = item.path("filename").asText("").trim();
            if (filename.isEmpty()) {
                String ext = guessExtFromContentType(contentType);
                filename = "qq-attachment-" + (list.size() + 1) + ext;
            }
            Long size = item.has("size") && item.get("size").isNumber() ? item.get("size").asLong() : null;
            list.add(ChannelInboundAttachmentDTO.builder()
                    .filename(filename)
                    .contentType(contentType.isEmpty() ? null : contentType)
                    .resourceLocator(url)
                    .resourceType("attachment")
                    .sizeBytes(size)
                    .build());
        }
        return list;
    }

    private static String guessExtFromContentType(String contentType) {
        if (contentType == null) {
            return ".bin";
        }
        String lower = contentType.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("png")) return ".png";
        if (lower.contains("jpeg") || lower.contains("jpg")) return ".jpg";
        if (lower.contains("webp")) return ".webp";
        if (lower.contains("gif")) return ".gif";
        if (lower.contains("pdf")) return ".pdf";
        if (lower.contains("csv")) return ".csv";
        return ".bin";
    }

    private final class GatewaySocketListener extends WebSocketListener {
        @Override public void onOpen(WebSocket ws, Response response) { logger.info("QQ Gateway WebSocket 握手成功"); }
        @Override public void onMessage(WebSocket ws, String text) { handleGatewayFrame(ws, text); }
        @Override public void onClosing(WebSocket ws, int code, String reason) { ws.close(WS_NORMAL_CLOSURE, "ack"); }
        @Override public void onClosed(WebSocket ws, int code, String reason) { onDisconnect(ws, "closed:" + code); }
        @Override public void onFailure(WebSocket ws, Throwable t, Response resp) { onDisconnect(ws, t != null ? t.getMessage() : "failure"); }

        private void onDisconnect(WebSocket ws, String reason) {
            if (activeWebSocket.compareAndSet(ws, null) && running.get()) {
                logger.warn("QQ Gateway WebSocket 断开（{}），触发退避重连", reason);
                scheduleReconnect(true);
            }
        }
    }

    private static void cancelFuture(AtomicReference<ScheduledFuture<?>> ref) {
        ScheduledFuture<?> future = ref.getAndSet(null);
        if (future != null) { future.cancel(false); }
    }

    private static void closeQuietly(WebSocket ws, String reason) {
        if (ws != null) {
            try { ws.close(WS_NORMAL_CLOSURE, reason); } catch (Throwable ignored) { }
        }
    }

    private static String firstNonBlank(String... candidates) {
        for (String c : candidates) {
            if (StringUtils.hasText(c)) { return c.trim(); }
        }
        return "";
    }
}
