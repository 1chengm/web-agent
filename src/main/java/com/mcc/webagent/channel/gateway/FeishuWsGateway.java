package com.mcc.webagent.channel.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lark.oapi.event.EventDispatcher;
import com.lark.oapi.service.im.ImService;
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
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 飞书官方长连接（WebSocket）入站网关（与 {@code controller} 同级，零公网 Webhook 暴露）：
 * <ul>
 *   <li>实现 {@link SmartLifecycle}，仅在 {@code webagent.channel.feishu.enabled=true} 且凭据完整时启动；</li>
 *   <li>外层采用显式有界单线程守护 {@link ThreadPoolExecutor} 异步执行 {@code wsClient.start()}，不阻塞应用启动主线程；</li>
 *   <li>订阅 {@code im.message.receive_v1}：过滤机器人自回环、精准清洗群聊机器人 {@code @_user_k} 并保留人类 {@code @name}、
 *       标记非文本消息后统一异步派发至 {@code channelExecutor}。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Component
@RequiredArgsConstructor
public class FeishuWsGateway implements SmartLifecycle {

    private static final Logger logger = LoggerFactory.getLogger(FeishuWsGateway.class);

    private static final String SENDER_TYPE_USER = "user";
    private static final String CHAT_TYPE_P2P = "p2p";
    private static final String CHAT_TYPE_DM = "dm";
    private static final String CHAT_TYPE_GROUP = "group";
    private static final String MESSAGE_TYPE_TEXT = "text";
    private static final String MENTIONED_TYPE_APP = "app";
    private static final int LIFECYCLE_PHASE = Integer.MAX_VALUE - 100;

    private final WebAgentProperties properties;

    private final FeishuBotHttpClient feishuBotHttpClient;

    private final ChannelIngressService channelIngressService;

    @Qualifier("jackson2ObjectMapper")
    private final ObjectMapper objectMapper;

    @Qualifier("channelExecutor")
    private final ExecutorService channelExecutor;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile com.lark.oapi.ws.Client wsClient;
    private volatile ExecutorService wsRunnerExecutor;
    private volatile String cachedBotOpenId;

    /**
     * 飞书群聊 {@code mentions} 条目轻量描述载体。
     */
    public record MentionMeta(String key, String openId, String name, boolean isBot) {
    }

    @Override
    public void start() {
        WebAgentProperties.Channel.Feishu cfg = properties.getChannel().getFeishu();
        if (cfg == null
                || !cfg.isEnabled()
                || !StringUtils.hasText(cfg.getAppId())
                || !StringUtils.hasText(cfg.getAppSecret())) {
            logger.debug("飞书长连接网关未启用或凭据不完整，跳过启动");
            return;
        }
        if (!running.compareAndSet(false, true)) {
            return;
        }

        ThreadPoolExecutor runner = new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(2),
                createDaemonThreadFactory("feishu-ws-runner-"),
                new ThreadPoolExecutor.DiscardPolicy());
        this.wsRunnerExecutor = runner;

        runner.execute(() -> connectAndStart(cfg));
    }

    @Override
    public void stop() {
        running.set(false);
        com.lark.oapi.ws.Client client = this.wsClient;
        this.wsClient = null;
        if (client != null) {
            try {
                client.close();
            } catch (Throwable t) {
                logger.warn("关闭飞书长连接客户端时发生异常：{}", t.getMessage());
            }
        }
        ExecutorService runner = this.wsRunnerExecutor;
        this.wsRunnerExecutor = null;
        if (runner != null) {
            runner.shutdownNow();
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

    private void connectAndStart(WebAgentProperties.Channel.Feishu cfg) {
        if (!running.get()) {
            return;
        }
        try {
            this.cachedBotOpenId = feishuBotHttpClient.fetchBotOpenId();
            if (StringUtils.hasText(this.cachedBotOpenId)) {
                logger.info("飞书长连接启动前已获取机器人 open_id={}", this.cachedBotOpenId);
            }

            EventDispatcher eventDispatcher = EventDispatcher.newBuilder("", "")
                    .onP2MessageReceiveV1(new ImService.P2MessageReceiveV1Handler() {
                        @Override
                        public void handle(P2MessageReceiveV1 event) {
                            handleReceiveEvent(event);
                        }
                    })
                    .build();

            String appId = cfg.getAppId().trim();
            String appSecret = cfg.getAppSecret().trim();
            String domain = FeishuBotHttpClient.resolveSdkDomain(cfg.getApiBaseUrl());

            com.lark.oapi.ws.Client client = new com.lark.oapi.ws.Client.Builder(appId, appSecret)
                    .domain(domain)
                    .eventHandler(eventDispatcher)
                    .autoReconnect(true)
                    .build();
            this.wsClient = client;

            if (!running.get()) {
                client.close();
                return;
            }
            logger.info("正在启动飞书官方长连接 WebSocket 网关，appId={}, domain={}", appId, domain);
            client.start();
        } catch (Throwable t) {
            if (running.get()) {
                logger.error("飞书长连接网关启动或运行异常：{}", t.getMessage(), t);
            }
        }
    }

    void handleReceiveEvent(P2MessageReceiveV1 event) {
        if (event == null || event.getEvent() == null) {
            return;
        }
        P2MessageReceiveV1Data data = event.getEvent();
        EventSender sender = data.getSender();
        EventMessage message = data.getMessage();
        if (sender == null || message == null) {
            return;
        }

        String configuredAppId = properties.getChannel().getFeishu().getAppId();
        String eventAppId = event.getHeader() != null && StringUtils.hasText(event.getHeader().getAppId())
                ? event.getHeader().getAppId()
                : configuredAppId;
        String eventId = event.getHeader() != null ? event.getHeader().getEventId() : null;

        UserId senderId = sender.getSenderId();
        String senderOpenId = senderId != null ? senderId.getOpenId() : null;
        String senderUnionId = senderId != null ? senderId.getUnionId() : null;

        List<MentionMeta> mentions = extractMentions(message.getMentions(), this.cachedBotOpenId);

        // 若群聊已缓存机器人 open_id 且本条消息未 @ 本机器人，则静默忽略
        if (CHAT_TYPE_GROUP.equalsIgnoreCase(message.getChatType())
                && StringUtils.hasText(this.cachedBotOpenId)
                && mentions.stream().noneMatch(MentionMeta::isBot)) {
            logger.debug("飞书群聊消息未 @ 本机器人，跳过处理，messageId={}", message.getMessageId());
            return;
        }

        Optional<ChannelInboundMessageDTO> parsed = buildInboundFromEventFields(
                objectMapper,
                eventAppId,
                eventId,
                sender.getSenderType(),
                senderOpenId,
                senderUnionId,
                message.getMessageId(),
                message.getChatId(),
                message.getChatType(),
                message.getMessageType(),
                message.getContent(),
                mentions);
        parsed.ifPresent(this::dispatchAsync);
    }

    private void dispatchAsync(ChannelInboundMessageDTO inbound) {
        try {
            channelExecutor.submit(() -> {
                try {
                    channelIngressService.handleInbound(inbound);
                } catch (Throwable t) {
                    logger.error("异步处理飞书入站消息异常，eventId={}, messageId={}, error={}",
                            inbound.getEventId(), inbound.getMessageId(), t.getMessage(), t);
                }
            });
        } catch (RejectedExecutionException ree) {
            logger.warn("IM 入站分发线程池队列已满，丢弃飞书消息，eventId={}, messageId={}",
                    inbound.getEventId(), inbound.getMessageId());
        }
    }

    /**
     * 精准清洗飞书群聊文本中的机器人 {@code @_user_k} 占位符，并将其他人类成员的占位符还原为 {@code @name}。
     */
    public static String cleanGroupText(String rawText, List<MentionMeta> mentions) {
        if (rawText == null) {
            return "";
        }
        String text = rawText;
        if (mentions != null && !mentions.isEmpty()) {
            for (MentionMeta mention : mentions) {
                if (mention == null || !StringUtils.hasText(mention.key())) {
                    continue;
                }
                if (mention.isBot()) {
                    text = text.replace(mention.key(), "");
                } else {
                    String replacement = StringUtils.hasText(mention.name())
                            ? "@" + mention.name().trim()
                            : "";
                    text = text.replace(mention.key(), replacement);
                }
            }
        }
        // 规范化水平连续空白，保留换行并去除首尾空白
        String normalized = text.replaceAll("[ \\t\\u00A0]+", " ");
        String[] lines = normalized.split("\\r?\\n", -1);
        StringBuilder sb = new StringBuilder(normalized.length());
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(lines[i].trim());
        }
        return sb.toString().trim();
    }

    /**
     * 将飞书事件字段解析为标准化 {@link ChannelInboundMessageDTO}：
     * <ul>
     *   <li>过滤 {@code senderType != "user"}（防机器人自回环）；</li>
     *   <li>私聊保留正文，群聊精准清洗机器人 {@code @} 占位并保留人类 {@code @name}；</li>
     *   <li>非 {@code text} 消息保留 {@code unsupportedMessageType = true}，由入站编排层友好回复提示。</li>
     * </ul>
     */
    public static Optional<ChannelInboundMessageDTO> buildInboundFromEventFields(
            ObjectMapper objectMapper,
            String appId,
            String eventId,
            String senderType,
            String senderOpenId,
            String senderUnionId,
            String messageId,
            String chatId,
            String chatType,
            String messageType,
            String rawContentJson,
            List<MentionMeta> mentions) {

        if (!SENDER_TYPE_USER.equalsIgnoreCase(trimToEmpty(senderType))) {
            return Optional.empty();
        }
        String safeOpenId = trimToEmpty(senderOpenId);
        String safeChatId = trimToEmpty(chatId);
        if (!StringUtils.hasText(safeOpenId) || !StringUtils.hasText(safeChatId)) {
            return Optional.empty();
        }

        ChannelChatScopeEnum chatScope = resolveChatScope(chatType);
        if (chatScope == null) {
            return Optional.empty();
        }

        String safeMessageId = trimToEmpty(messageId);
        String safeEventId = StringUtils.hasText(eventId) ? eventId.trim() : safeMessageId;
        String safeMsgType = trimToEmpty(messageType);
        String safeGroupId = chatScope == ChannelChatScopeEnum.GROUP ? safeChatId : "";

        if (!MESSAGE_TYPE_TEXT.equalsIgnoreCase(safeMsgType)) {
            return Optional.of(ChannelInboundMessageDTO.builder()
                    .channelType(ChannelTypeEnum.FEISHU)
                    .appId(trimToEmpty(appId))
                    .chatScope(chatScope)
                    .eventId(safeEventId)
                    .messageId(safeMessageId)
                    .externalChatId(safeChatId)
                    .externalGroupId(safeGroupId)
                    .externalUserId(safeOpenId)
                    .unionId(trimToNull(senderUnionId))
                    .textContent("")
                    .unsupportedMessageType(true)
                    .rawMessageType(safeMsgType)
                    .build());
        }

        String extractedText = extractTextFromContentJson(objectMapper, rawContentJson);
        String cleanedText = chatScope == ChannelChatScopeEnum.GROUP
                ? cleanGroupText(extractedText, mentions)
                : extractedText.trim();

        return Optional.of(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId(trimToEmpty(appId))
                .chatScope(chatScope)
                .eventId(safeEventId)
                .messageId(safeMessageId)
                .externalChatId(safeChatId)
                .externalGroupId(safeGroupId)
                .externalUserId(safeOpenId)
                .unionId(trimToNull(senderUnionId))
                .textContent(cleanedText)
                .unsupportedMessageType(false)
                .rawMessageType(MESSAGE_TYPE_TEXT)
                .build());
    }

    private static List<MentionMeta> extractMentions(MentionEvent[] rawMentions, String botOpenId) {
        if (rawMentions == null || rawMentions.length == 0) {
            return Collections.emptyList();
        }
        List<MentionMeta> list = new ArrayList<>(rawMentions.length);
        for (MentionEvent m : rawMentions) {
            if (m == null) {
                continue;
            }
            String openId = m.getId() != null ? trimToEmpty(m.getId().getOpenId()) : "";
            boolean isBot;
            if (StringUtils.hasText(botOpenId)) {
                isBot = botOpenId.equals(openId);
            } else {
                isBot = MENTIONED_TYPE_APP.equalsIgnoreCase(trimToEmpty(m.getMentionedType()))
                        || (rawMentions.length == 1 && !StringUtils.hasText(m.getTenantKey()));
            }
            list.add(new MentionMeta(trimToEmpty(m.getKey()), openId, trimToEmpty(m.getName()), isBot));
        }
        return list;
    }

    private static String extractTextFromContentJson(ObjectMapper objectMapper, String rawContentJson) {
        if (!StringUtils.hasText(rawContentJson)) {
            return "";
        }
        try {
            JsonNode root = objectMapper.readTree(rawContentJson);
            if (root != null && root.has("text")) {
                return root.path("text").asText("");
            }
            return "";
        } catch (Exception e) {
            return rawContentJson.trim();
        }
    }

    private static ChannelChatScopeEnum resolveChatScope(String chatType) {
        String normalized = trimToEmpty(chatType);
        if (CHAT_TYPE_P2P.equalsIgnoreCase(normalized) || CHAT_TYPE_DM.equalsIgnoreCase(normalized)) {
            return ChannelChatScopeEnum.DM;
        }
        if (CHAT_TYPE_GROUP.equalsIgnoreCase(normalized)) {
            return ChannelChatScopeEnum.GROUP;
        }
        return null;
    }

    private static ThreadFactory createDaemonThreadFactory(String prefix) {
        AtomicInteger counter = new AtomicInteger(1);
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + counter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
    }

    private static String trimToEmpty(String value) {
        return value != null ? value.trim() : "";
    }

    private static String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }
}
