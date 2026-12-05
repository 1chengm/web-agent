package com.mcc.webagent.channel.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lark.oapi.event.EventDispatcher;
import com.lark.oapi.service.im.ImService;
import com.lark.oapi.service.im.v1.model.EventMessage;
import com.lark.oapi.service.im.v1.model.EventSender;
import com.lark.oapi.service.im.v1.model.MentionEvent;
import com.lark.oapi.service.im.v1.model.P2MessageReceiveV1;
import com.lark.oapi.service.im.v1.model.UserId;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.rpc.http.FeishuBotHttpClient;
import com.mcc.webagent.service.ChannelIngressService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.ExecutorService;

/**
 * 飞书官方长连接（WebSocket）入站网关：基于 Java 21 虚拟线程非阻塞拉起 SDK 长连接，
 * 过滤机器人自回环、校验并剥离群聊 {@code @bot} 占位符、提取文本并异步派发至 {@code channelExecutor}。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Component
@RequiredArgsConstructor
public class FeishuWsGateway extends AbstractChannelWsGateway {

    private final WebAgentProperties properties;
    private final FeishuBotHttpClient feishuBotHttpClient;
    private final ChannelIngressService channelIngressService;

    @Qualifier("jackson2ObjectMapper")
    private final ObjectMapper objectMapper;

    @Qualifier("channelExecutor")
    private final ExecutorService channelExecutor;

    private volatile com.lark.oapi.ws.Client wsClient;
    private volatile Thread wsRunnerThread;
    volatile String cachedBotOpenId;

    @Override protected String gatewayName() { return "飞书"; }
    @Override protected ChannelIngressService ingressService() { return channelIngressService; }
    @Override protected ExecutorService channelExecutor() { return channelExecutor; }

    @Override
    protected boolean isConfigured() {
        WebAgentProperties.Channel.Feishu cfg = properties.getChannel().getFeishu();
        return cfg != null && cfg.isEnabled()
                && StringUtils.hasText(cfg.getAppId())
                && StringUtils.hasText(cfg.getAppSecret());
    }

    @Override
    protected void doStart() {
        this.wsRunnerThread = Thread.ofVirtual().name("feishu-ws-runner").start(this::connectAndStart);
    }

    @Override
    protected void doStop() {
        com.lark.oapi.ws.Client client = this.wsClient;
        this.wsClient = null;
        if (client != null) {
            try { client.close(); } catch (Throwable t) { logger.warn("关闭飞书长连接异常：{}", t.getMessage()); }
        }
        Thread runner = this.wsRunnerThread;
        this.wsRunnerThread = null;
        if (runner != null) {
            runner.interrupt();
        }
    }

    private void connectAndStart() {
        if (!running.get()) {
            return;
        }
        WebAgentProperties.Channel.Feishu cfg = properties.getChannel().getFeishu();
        try {
            this.cachedBotOpenId = feishuBotHttpClient.fetchBotOpenId();
            EventDispatcher dispatcher = EventDispatcher.newBuilder("", "")
                    .onP2MessageReceiveV1(new ImService.P2MessageReceiveV1Handler() {
                        @Override
                        public void handle(P2MessageReceiveV1 event) { handleReceiveEvent(event); }
                    })
                    .build();

            String appId = cfg.getAppId().trim();
            String domain = FeishuBotHttpClient.resolveSdkDomain(cfg.getApiBaseUrl());
            com.lark.oapi.ws.Client client = new com.lark.oapi.ws.Client.Builder(appId, cfg.getAppSecret().trim())
                    .domain(domain)
                    .eventHandler(dispatcher)
                    .autoReconnect(true)
                    .build();
            this.wsClient = client;
            if (!running.get()) {
                client.close();
                return;
            }
            logger.info("启动飞书官方长连接 WebSocket 网关：appId={}, domain={}, botOpenId={}", appId, domain, cachedBotOpenId);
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
        EventSender sender = event.getEvent().getSender();
        EventMessage message = event.getEvent().getMessage();
        if (sender == null || message == null || !"user".equalsIgnoreCase(safe(sender.getSenderType()))) {
            return;
        }

        UserId senderId = sender.getSenderId();
        String openId = senderId != null ? safe(senderId.getOpenId()) : "";
        String chatId = safe(message.getChatId());
        String chatType = safe(message.getChatType());
        ChannelChatScopeEnum scope = "p2p".equalsIgnoreCase(chatType) ? ChannelChatScopeEnum.DM
                : ("group".equalsIgnoreCase(chatType) ? ChannelChatScopeEnum.GROUP : null);
        if (openId.isEmpty() || chatId.isEmpty() || scope == null) {
            return;
        }

        MentionEvent[] mentions = message.getMentions();
        if (scope == ChannelChatScopeEnum.GROUP && StringUtils.hasText(this.cachedBotOpenId)
                && (mentions == null || Arrays.stream(mentions).noneMatch(m -> isBotMention(m, this.cachedBotOpenId, mentions.length)))) {
            return;
        }

        String appId = (event.getHeader() != null && StringUtils.hasText(event.getHeader().getAppId()))
                ? event.getHeader().getAppId().trim()
                : safe(properties.getChannel().getFeishu().getAppId());
        String msgId = safe(message.getMessageId());
        String eventId = (event.getHeader() != null && StringUtils.hasText(event.getHeader().getEventId()))
                ? event.getHeader().getEventId().trim()
                : msgId;
        String msgType = safe(message.getMessageType());
        boolean unsupported = !"text".equalsIgnoreCase(msgType);
        String textContent = unsupported ? ""
                : (scope == ChannelChatScopeEnum.GROUP
                        ? stripBotMentions(extractText(message.getContent()), mentions, this.cachedBotOpenId)
                        : extractText(message.getContent()).trim());

        dispatchAsync(ChannelInboundMessageDTO.builder()
                .channelType(ChannelTypeEnum.FEISHU)
                .appId(appId)
                .chatScope(scope)
                .eventId(eventId)
                .messageId(msgId)
                .externalChatId(chatId)
                .externalGroupId(scope == ChannelChatScopeEnum.GROUP ? chatId : "")
                .externalUserId(openId)
                .unionId(senderId != null && StringUtils.hasText(senderId.getUnionId()) ? senderId.getUnionId().trim() : null)
                .textContent(textContent)
                .unsupportedMessageType(unsupported)
                .rawMessageType(unsupported ? msgType : "text")
                .build());
    }

    private String extractText(String rawContentJson) {
        if (!StringUtils.hasText(rawContentJson)) {
            return "";
        }
        try {
            JsonNode root = objectMapper.readTree(rawContentJson);
            return root != null && root.has("text") ? root.path("text").asText("") : "";
        } catch (Exception e) {
            return rawContentJson.trim();
        }
    }

    private static String stripBotMentions(String rawText, MentionEvent[] mentions, String botOpenId) {
        String text = Objects.toString(rawText, "");
        if (mentions != null) {
            for (MentionEvent m : mentions) {
                if (m != null && StringUtils.hasText(m.getKey())) {
                    String repl = isBotMention(m, botOpenId, mentions.length) ? ""
                            : (StringUtils.hasText(m.getName()) ? "@" + m.getName().trim() : "");
                    text = text.replace(m.getKey(), repl);
                }
            }
        }
        return text.replaceAll("[ \\t\\u00A0]+", " ").trim();
    }

    private static boolean isBotMention(MentionEvent m, String botOpenId, int total) {
        if (m == null) {
            return false;
        }
        String openId = m.getId() != null ? safe(m.getId().getOpenId()) : "";
        if (StringUtils.hasText(botOpenId)) {
            return botOpenId.equals(openId);
        }
        return "app".equalsIgnoreCase(safe(m.getMentionedType())) || (total == 1 && !StringUtils.hasText(m.getTenantKey()));
    }

    private static String safe(String value) {
        return value != null ? value.trim() : "";
    }
}
