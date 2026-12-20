package com.mcc.webagent.rpc.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.lark.oapi.Client;
import com.lark.oapi.core.response.RawResponse;
import com.lark.oapi.core.token.AccessTokenType;
import com.lark.oapi.service.im.v1.model.CreateFileReq;
import com.lark.oapi.service.im.v1.model.CreateFileReqBody;
import com.lark.oapi.service.im.v1.model.CreateFileResp;
import com.lark.oapi.service.im.v1.model.CreateMessageReq;
import com.lark.oapi.service.im.v1.model.CreateMessageReqBody;
import com.lark.oapi.service.im.v1.model.CreateMessageResp;
import com.lark.oapi.service.im.v1.model.GetMessageReq;
import com.lark.oapi.service.im.v1.model.GetMessageResourceReq;
import com.lark.oapi.service.im.v1.model.GetMessageResourceResp;
import com.lark.oapi.service.im.v1.model.GetMessageResp;
import com.lark.oapi.service.im.v1.model.Message;
import com.lark.oapi.service.im.v1.model.ReplyMessageReq;
import com.lark.oapi.service.im.v1.model.ReplyMessageReqBody;
import com.lark.oapi.service.im.v1.model.ReplyMessageResp;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.JsonUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.ChannelInboundAttachmentDTO;
import com.mcc.webagent.model.param.FeishuDownloadResourceParam;
import com.mcc.webagent.model.param.FeishuSendMessageParam;
import com.mcc.webagent.model.param.FeishuUploadFileParam;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 飞书开放平台出站防腐层客户端（ACL）：
 * 封装官方 {@code oapi-sdk}（2.8.2）消息回复、文件上传与机器人信息查询，严禁依赖任何 {@code service.*}。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class FeishuBotHttpClient {


    private static final String DEFAULT_FEISHU_DOMAIN = "https://open.feishu.cn";
    private static final String OPEN_APIS_SUFFIX = "/open-apis";
    private static final String BOT_INFO_PATH = "/open-apis/bot/v3/info";
    private static final String MSG_TYPE_TEXT = "text";
    private static final String MSG_TYPE_FILE = "file";
    private static final String DEFAULT_FILE_TYPE = "stream";
    private static final long REQUEST_TIMEOUT_SECONDS = 30L;

    private final WebAgentProperties properties;

    private final Object clientLock = new Object();
    private volatile Client sdkClient;
    private volatile String cachedClientKey;

    /**
     * 发送飞书消息：优先使用 {@code replyMessage} 挂载在 {@code replyToMessageId} 下，
     * 无父消息 ID 时回退至 {@code createMessage(receive_id_type=chat_id/open_id)}。
     *
     * @param param 发送消息参数
     * @return 飞书平台返回的消息 ID
     */
    public String sendReply(FeishuSendMessageParam param) {
        if (param == null) {
            throw BusinessException.badRequest("飞书发送消息参数不能为空");
        }
        String msgType = StringUtils.hasText(param.getMsgType()) ? param.getMsgType().trim() : MSG_TYPE_TEXT;
        String contentJson = resolveContentJson(param, msgType);
        Client client = getOrCreateClient();

        try {
            if (StringUtils.hasText(param.getReplyToMessageId())) {
                ReplyMessageReq req = ReplyMessageReq.newBuilder()
                        .messageId(param.getReplyToMessageId().trim())
                        .replyMessageReqBody(ReplyMessageReqBody.newBuilder()
                                .msgType(msgType)
                                .content(contentJson)
                                .build())
                        .build();
                ReplyMessageResp resp = client.im().v1().message().reply(req);
                if (!resp.success()) {
                    log.warn("飞书 replyMessage 失败：code={}, msg={}, reqId={}",
                            resp.getCode(), resp.getMsg(), resp.getRequestId());
                    throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "飞书回复消息失败：" + resp.getMsg());
                }
                return resp.getData() != null ? resp.getData().getMessageId() : "";
            }

            if (!StringUtils.hasText(param.getChatId())) {
                throw BusinessException.badRequest("飞书发送消息缺少 replyToMessageId 与 chatId");
            }
            String receiveId = param.getChatId().trim();
            CreateMessageReq req = CreateMessageReq.newBuilder()
                    .receiveIdType(resolveReceiveIdType(receiveId))
                    .createMessageReqBody(CreateMessageReqBody.newBuilder()
                            .receiveId(receiveId)
                            .msgType(msgType)
                            .content(contentJson)
                            .build())
                    .build();
            CreateMessageResp resp = client.im().v1().message().create(req);
            if (!resp.success()) {
                log.warn("飞书 createMessage 失败：code={}, msg={}, reqId={}",
                        resp.getCode(), resp.getMsg(), resp.getRequestId());
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "飞书发送消息失败：" + resp.getMsg());
            }
            return resp.getData() != null ? resp.getData().getMessageId() : "";
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.warn("调用飞书消息接口异常：{}", e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "调用飞书消息接口异常", e);
        }
    }

    /**
     * 上传二进制文件至飞书 {@code im/v1/files}（默认 {@code file_type=stream}）获取 {@code file_key} 后发送文件消息。
     *
     * @param param 文件上传与发送参数
     * @return 发送成功后的飞书消息 ID
     */
    public String uploadAndSendFile(FeishuUploadFileParam param) {
        if (param == null || param.getFileBytes() == null || param.getFileBytes().length == 0) {
            throw BusinessException.badRequest("飞书上传文件内容不能为空");
        }
        String safeFilename = StringUtils.hasText(param.getFilename()) ? param.getFilename().trim() : "presentation.pptx";
        String fileType = StringUtils.hasText(param.getFileType()) ? param.getFileType().trim() : DEFAULT_FILE_TYPE;
        Client client = getOrCreateClient();

        Path tempFile = null;
        try {
            tempFile = Files.createTempFile("feishu-upload-", ".tmp");
            Files.write(tempFile, param.getFileBytes());

            CreateFileReq req = CreateFileReq.newBuilder()
                    .createFileReqBody(CreateFileReqBody.newBuilder()
                            .fileType(fileType)
                            .fileName(safeFilename)
                            .file(tempFile.toFile())
                            .build())
                    .build();
            CreateFileResp resp = client.im().v1().file().create(req);
            if (!resp.success() || resp.getData() == null || !StringUtils.hasText(resp.getData().getFileKey())) {
                log.warn("飞书上传文件失败：code={}, msg={}, reqId={}",
                        resp.getCode(), resp.getMsg(), resp.getRequestId());
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "飞书上传文件失败：" + resp.getMsg());
            }

            String fileKey = resp.getData().getFileKey().trim();
            String contentJson = JsonUtils.toJson(Map.of("file_key", fileKey));
            return sendReply(FeishuSendMessageParam.builder()
                    .replyToMessageId(param.getReplyToMessageId())
                    .chatId(param.getChatId())
                    .msgType(MSG_TYPE_FILE)
                    .contentJson(contentJson)
                    .build());
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.warn("飞书文件上传或发送异常：{}", e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "飞书文件发送失败", e);
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (Exception ignored) {
                    // 临时文件清理失败不阻断主流程
                }
            }
        }
    }

    /**
     * 下载飞书入站消息中的文件或图片资源（{@code GET /open-apis/im/v1/messages/{message_id}/resources/{file_key}}）。
     */
    public byte[] downloadMessageResource(FeishuDownloadResourceParam param) {
        if (param == null || !StringUtils.hasText(param.getMessageId()) || !StringUtils.hasText(param.getFileKey())) {
            throw BusinessException.badRequest("飞书下载消息资源缺少 messageId 或 fileKey");
        }
        String messageId = param.getMessageId().trim();
        String fileKey = param.getFileKey().trim();
        String safeType = StringUtils.hasText(param.getResourceType()) ? param.getResourceType().trim() : "file";
        Client client = getOrCreateClient();
        try {
            GetMessageResourceReq req = GetMessageResourceReq.newBuilder()
                    .messageId(messageId)
                    .fileKey(fileKey)
                    .type(safeType)
                    .build();
            GetMessageResourceResp resp = client.im().v1().messageResource().get(req);
            if (resp == null || !resp.success() || resp.getData() == null) {
                log.warn("下载飞书消息资源失败：messageId={}, fileKey={}, code={}, msg={}",
                        messageId, fileKey, resp != null ? resp.getCode() : -1, resp != null ? resp.getMsg() : "null");
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "下载飞书附件失败");
            }
            byte[] data = resp.getData().toByteArray();
            if (param.getMaxBytes() > 0L && data.length > param.getMaxBytes()) {
                throw BusinessException.of(ErrorCodeEnum.FILE_SIZE_EXCEEDED, "附件超过大小限制");
            }
            return data;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.warn("下载飞书消息资源异常：messageId={}, fileKey={}, error={}", messageId, fileKey, e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "下载飞书附件异常", e);
        }
    }

    /**
     * 按父消息 ID 查询飞书被引用消息中的文件/图片附件元数据（{@code GET /open-apis/im/v1/messages/{message_id}}）；
     * SDK {@link Message} 止步于本防腐层，对外仅返回内部 {@link ChannelInboundAttachmentDTO}，无权限或非附件消息时优雅返回空列表。
     */
    public List<ChannelInboundAttachmentDTO> fetchMessageAttachments(String messageId) {
        if (!StringUtils.hasText(messageId)) {
            return List.of();
        }
        String trimmedId = messageId.trim();
        try {
            GetMessageResp resp = getOrCreateClient().im().v1().message().get(GetMessageReq.newBuilder()
                    .messageId(trimmedId)
                    .build());
            if (resp == null || !resp.success() || resp.getData() == null
                    || resp.getData().getItems() == null || resp.getData().getItems().length == 0) {
                log.warn("查询飞书引用父消息失败：messageId={}, code={}, msg={}",
                        trimmedId, resp != null ? resp.getCode() : -1, resp != null ? resp.getMsg() : "null");
                return List.of();
            }
            Message item = resp.getData().getItems()[0];
            String content = item != null && item.getBody() != null ? item.getBody().getContent() : null;
            return parseAttachments(item != null ? item.getMsgType() : null, content, trimmedId);
        } catch (Exception e) {
            log.warn("查询飞书引用父消息异常（已降级忽略）：messageId={}, error={}", trimmedId, e.getMessage());
            return List.of();
        }
    }

    /**
     * 解析飞书 {@code file} / {@code image} / {@code post} 消息体中的附件元数据（飞书入站网关与引用反查边界共享）。
     */
    public static List<ChannelInboundAttachmentDTO> parseAttachments(
            String msgType, String rawContentJson, String sourceMessageId) {
        JsonNode root = StringUtils.hasText(msgType) ? JsonUtils.readTreeOrNull(rawContentJson) : null;
        if (root == null || !root.isObject()) {
            return List.of();
        }
        return switch (msgType.trim().toLowerCase(Locale.ROOT)) {
            case "file" -> {
                String key = root.path("file_key").asText("").trim();
                if (key.isEmpty()) {
                    yield List.of();
                }
                String name = root.path("file_name").asText("").trim();
                if (name.isEmpty()) {
                    name = "feishu-file-" + key.substring(0, Math.min(8, key.length()));
                }
                yield List.of(ChannelInboundAttachmentDTO.builder()
                        .filename(name)
                        .resourceLocator(key)
                        .resourceType("file")
                        .sourceMessageId(sourceMessageId)
                        .build());
            }
            case "image" -> {
                String key = root.path("image_key").asText("").trim();
                yield key.isEmpty() ? List.of() : List.of(buildImageAttachment(key, sourceMessageId));
            }
            case "post" -> {
                JsonNode postNode = resolvePostNode(root);
                if (postNode == null || !postNode.path("content").isArray()) {
                    yield List.of();
                }
                List<ChannelInboundAttachmentDTO> list = new ArrayList<>();
                for (JsonNode row : postNode.path("content")) {
                    if (!row.isArray()) {
                        continue;
                    }
                    for (JsonNode elem : row) {
                        if ("img".equalsIgnoreCase(elem.path("tag").asText(""))) {
                            String key = elem.path("image_key").asText("").trim();
                            if (!key.isEmpty()) {
                                list.add(buildImageAttachment(key, sourceMessageId));
                            }
                        }
                    }
                }
                yield List.copyOf(list);
            }
            default -> List.of();
        };
    }

    /**
     * 定位飞书 {@code post} 富文本实际正文节点（兼容顶层直出与 {@code zh_cn/en_us} 语言包装）。
     */
    public static JsonNode resolvePostNode(JsonNode root) {
        if (root == null || !root.isObject()) {
            return null;
        }
        if (root.path("content").isArray()) {
            return root;
        }
        for (String locale : new String[]{"zh_cn", "en_us", "ja_jp"}) {
            if (root.path(locale).isObject()) {
                return root.get(locale);
            }
        }
        for (Map.Entry<String, JsonNode> entry : root.properties()) {
            if (entry.getValue().isObject() && entry.getValue().has("content")) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static ChannelInboundAttachmentDTO buildImageAttachment(String imageKey, String sourceMessageId) {
        return ChannelInboundAttachmentDTO.builder()
                .filename("feishu-image-" + imageKey.substring(0, Math.min(8, imageKey.length())) + ".png")
                .contentType("image/png")
                .resourceLocator(imageKey)
                .resourceType("image")
                .sourceMessageId(sourceMessageId)
                .build();
    }

    /**
     * 拉取飞书机器人自身 {@code open_id}（{@code GET /open-apis/bot/v3/info}），用于群聊精准识别 {@code @Bot}；
     * 失败时降级返回 {@code null} 不阻断网关启动。
     */
    public String fetchBotOpenId() {
        try {
            Client client = getOrCreateClient();
            RawResponse raw = client.get(BOT_INFO_PATH, null, AccessTokenType.Tenant);
            if (raw == null || raw.getStatusCode() < 200 || raw.getStatusCode() >= 300 || raw.getBody() == null) {
                log.warn("查询飞书 bot/v3/info 返回非 2xx：status={}", raw != null ? raw.getStatusCode() : -1);
                return null;
            }
            String body = new String(raw.getBody(), StandardCharsets.UTF_8);
            JsonNode root = JsonUtils.readTree(body);
            String openId = root.path("bot").path("open_id").asText("").trim();
            return StringUtils.hasText(openId) ? openId : null;
        } catch (Exception e) {
            log.warn("拉取飞书机器人 open_id 失败（将降级依赖事件 mention 类型识别）：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 将配置的 {@code apiBaseUrl}（如 {@code https://open.feishu.cn/open-apis}）规范化为 SDK 期望的根域名。
     */
    public static String resolveSdkDomain(String apiBaseUrl) {
        if (!StringUtils.hasText(apiBaseUrl)) {
            return DEFAULT_FEISHU_DOMAIN;
        }
        String trimmed = apiBaseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.endsWith(OPEN_APIS_SUFFIX)) {
            trimmed = trimmed.substring(0, trimmed.length() - OPEN_APIS_SUFFIX.length());
        }
        return StringUtils.hasText(trimmed) ? trimmed : DEFAULT_FEISHU_DOMAIN;
    }

    private String resolveContentJson(FeishuSendMessageParam param, String msgType) {
        if (StringUtils.hasText(param.getContentJson())) {
            return param.getContentJson();
        }
        if (MSG_TYPE_TEXT.equals(msgType)) {
            try {
                String safeText = param.getText() != null ? param.getText() : "";
                return JsonUtils.toJson(Map.of("text", safeText));
            } catch (Exception e) {
                throw BusinessException.of(ErrorCodeEnum.SYSTEM_ERROR, "序列化飞书文本消息失败", e);
            }
        }
        throw BusinessException.badRequest("飞书消息内容不能为空");
    }

    private static String resolveReceiveIdType(String receiveId) {
        if (receiveId.startsWith("ou_")) {
            return "open_id";
        }
        return "chat_id";
    }

    private Client getOrCreateClient() {
        WebAgentProperties.Channel.Feishu cfg = properties.getChannel().getFeishu();
        String appId = cfg.getAppId() != null ? cfg.getAppId().trim() : "";
        String appSecret = cfg.getAppSecret() != null ? cfg.getAppSecret().trim() : "";
        if (!StringUtils.hasText(appId) || !StringUtils.hasText(appSecret)) {
            throw BusinessException.of(ErrorCodeEnum.CHANNEL_UNSUPPORTED, "飞书机器人未配置 appId 或 appSecret");
        }
        String domain = resolveSdkDomain(cfg.getApiBaseUrl());
        String key = appId + "|" + appSecret.hashCode() + "|" + domain;
        Client existing = this.sdkClient;
        if (existing != null && key.equals(this.cachedClientKey)) {
            return existing;
        }
        synchronized (clientLock) {
            if (this.sdkClient != null && key.equals(this.cachedClientKey)) {
                return this.sdkClient;
            }
            this.sdkClient = Client.newBuilder(appId, appSecret)
                    .openBaseUrl(domain)
                    .requestTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .build();
            this.cachedClientKey = key;
            return this.sdkClient;
        }
    }
}
