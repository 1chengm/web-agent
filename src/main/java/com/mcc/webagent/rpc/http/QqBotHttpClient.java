package com.mcc.webagent.rpc.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.ExpiringCache;
import com.mcc.webagent.common.util.JsonUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.param.QqSendMessageParam;
import com.mcc.webagent.model.param.QqUploadMediaParam;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.core.retry.Retryable;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * QQ 开放平台机器人 OpenAPI v2 纯出站防腐层客户端（ACL，严禁依赖任何 {@code service.*}）：
 * <ul>
 *   <li>{@code getAppAccessToken}：使用 JVM 内存缓存，按 {@code expires_in - 120s} 续期，401 自动失效刷新；</li>
 *   <li>{@code getGatewayUrl}：严格使用 {@code Authorization: QQBot <token>}；</li>
 *   <li>{@code nextMsgSeq}：使用有界带过期清理的 JVM 内存计数器（TTL 10 分钟、容量上限 10,000）递增被动回复序号；</li>
 *   <li>{@code uploadAndSendFile}：{@code file_type=4} + {@code file_name} + {@code srv_send_msg=false}，
 *       公网 {@code https://} 优先走 {@code url} 零堆膨胀，本地开发态降级 {@code file_data} Base64，再发 {@code msg_type=7}。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class QqBotHttpClient {

    private static final String DEFAULT_TOKEN_URL = "https://bots.qq.com/app/getAppAccessToken";
    private static final String DEFAULT_API_BASE_URL = "https://api.sgroup.qq.com";
    private static final String SANDBOX_API_BASE_URL = "https://sandbox.api.sgroup.qq.com";
    private static final String AUTH_HEADER_PREFIX = "QQBot ";
    private static final int DEFAULT_TOKEN_EXPIRES_SECONDS = 7200;
    private static final int TOKEN_REFRESH_LEAD_SECONDS = 120;
    private static final int MIN_TOKEN_CACHE_SECONDS = 60;
    private static final long MSG_SEQ_TTL_MS = Duration.ofMinutes(10).toMillis();
    private static final int LOCAL_SEQ_MAP_CAP = 10_000;
    private static final int MSG_TYPE_RICH_MEDIA = 7;
    private static final int DEFAULT_FILE_TYPE_GENERIC = 4;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);

    private final WebAgentProperties properties;

    @Qualifier("externalHttpClient")
    private final HttpClient httpClient;

    @Qualifier("externalHttpRetryTemplate")
    private final RetryTemplate retryTemplate;

    private final ExpiringCache<AtomicInteger> msgSeqCache = new ExpiringCache<>(LOCAL_SEQ_MAP_CAP);
    private final ReentrantLock tokenRefreshLock = new ReentrantLock();
    private volatile CachedToken cachedToken;

    private record CachedToken(String value, long expiresAtEpochSec) {
    }

    /**
     * 下载 QQ 入站消息附件字节流（仅允许公网 HTTPS URL，限制最大体积防止 OOM 与 SSRF）。
     */
    public byte[] downloadAttachmentBytes(String rawUrl, long maxBytes) {
        if (!isPublicHttpsUrl(rawUrl)) {
            throw BusinessException.badRequest("QQ 附件下载地址非法（仅允许公网 HTTPS）");
        }
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(rawUrl.trim()))
                    .timeout(REQUEST_TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<byte[]> resp = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300 || resp.body() == null) {
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "下载 QQ 附件失败（status=" + resp.statusCode() + "）");
            }
            if (maxBytes > 0L && resp.body().length > maxBytes) {
                throw BusinessException.of(ErrorCodeEnum.FILE_SIZE_EXCEEDED, "QQ 附件体积超过上限");
            }
            return resp.body();
        } catch (BusinessException e) {
            throw e;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "下载 QQ 附件被中断", ie);
        } catch (Exception e) {
            log.warn("下载 QQ 附件异常：url={}, error={}", rawUrl, e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "下载 QQ 附件失败", e);
        }
    }

    /**
     * 获取 QQ 开放平台应用级 {@code access_token}（命中 JVM 内存缓存直接返回，过期则向官方鉴权接口换取）。
     */
    public String getAppAccessToken() {
        WebAgentProperties.Channel.QqBot cfg = properties.getChannel().getQqBot();
        String appId = trimToEmpty(cfg != null ? cfg.getAppId() : null);
        String clientSecret = trimToEmpty(cfg != null ? cfg.getClientSecret() : null);
        if (!StringUtils.hasText(appId) || !StringUtils.hasText(clientSecret)) {
            throw BusinessException.of(ErrorCodeEnum.CHANNEL_UNSUPPORTED, "QQ 机器人未配置 appId 或 clientSecret");
        }

        CachedToken current = this.cachedToken;
        long nowEpochSec = Instant.now().getEpochSecond();
        if (current != null && StringUtils.hasText(current.value()) && nowEpochSec < current.expiresAtEpochSec()) {
            return current.value();
        }

        tokenRefreshLock.lock();
        try {
            CachedToken rechecked = this.cachedToken;
            if (rechecked != null
                    && StringUtils.hasText(rechecked.value())
                    && Instant.now().getEpochSecond() < rechecked.expiresAtEpochSec()) {
                return rechecked.value();
            }

            String tokenUrl = StringUtils.hasText(cfg.getTokenUrl()) ? cfg.getTokenUrl().trim() : DEFAULT_TOKEN_URL;
            Map<String, String> payload = new LinkedHashMap<>(2);
            payload.put("appId", appId);
            payload.put("clientSecret", clientSecret);

            try {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(tokenUrl))
                        .timeout(REQUEST_TIMEOUT)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                JsonUtils.toJson(payload), StandardCharsets.UTF_8))
                        .build();

                HttpResponse<String> response = sendWithRetry("qq-bot-access-token", request);
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    log.warn("获取 QQ access_token 返回非 2xx：status={}, body={}", response.statusCode(), response.body());
                    throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 QQ Bot 访问令牌失败");
                }

                JsonNode root = JsonUtils.readTree(response.body());
                String token = root.path("access_token").asText("").trim();
                if (!StringUtils.hasText(token)) {
                    log.warn("QQ getAppAccessToken 未返回有效 access_token：body={}", response.body());
                    throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "QQ Bot 未返回有效访问令牌");
                }
                int expiresIn = parseExpiresIn(root.path("expires_in"));
                int cacheTtl = Math.max(MIN_TOKEN_CACHE_SECONDS, expiresIn - TOKEN_REFRESH_LEAD_SECONDS);

                this.cachedToken = new CachedToken(token, Instant.now().getEpochSecond() + cacheTtl);
                return token;
            } catch (BusinessException e) {
                throw e;
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 QQ Bot 访问令牌被中断", ie);
            } catch (Exception e) {
                log.warn("调用 QQ getAppAccessToken 接口异常：{}", e.getMessage());
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "连接 QQ 鉴权服务失败", e);
            }
        } finally {
            tokenRefreshLock.unlock();
        }
    }

    /**
     * 获取 QQ 机器人 WebSocket Gateway 连接地址（{@code GET /gateway}，严格携带 {@code Authorization: QQBot <token>}）。
     */
    public String getGatewayUrl() {
        String url = resolveApiBaseUrl() + "/gateway";
        String token = getAppAccessToken();
        try {
            HttpResponse<String> response = sendAuthorizedGet(url, token);
            if (response.statusCode() == 401) {
                invalidateAccessToken();
                token = getAppAccessToken();
                response = sendAuthorizedGet(url, token);
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("调用 QQ GET /gateway 返回非 2xx：status={}, body={}", response.statusCode(), response.body());
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 QQ Gateway 地址失败");
            }
            JsonNode root = JsonUtils.readTree(response.body());
            String wsUrl = root.path("url").asText("").trim();
            if (!StringUtils.hasText(wsUrl)) {
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "QQ Gateway 响应缺少 url");
            }
            return wsUrl;
        } catch (BusinessException e) {
            throw e;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 QQ Gateway 地址被中断", ie);
        } catch (Exception e) {
            log.warn("调用 QQ GET /gateway 异常：{}", e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 QQ Gateway 地址失败", e);
        }
    }

    /**
     * 按 {@code msg_id} 生成严格递增的被动回复序号 {@code msg_seq}（基于 {@link ExpiringCache}，TTL 10 分钟、上限 10,000）。
     */
    public int nextMsgSeq(String msgId) {
        if (!StringUtils.hasText(msgId)) {
            return 1;
        }
        return msgSeqCache.computeIfAbsentOrExpired(msgId.trim(), MSG_SEQ_TTL_MS, () -> new AtomicInteger(0))
                .incrementAndGet();
    }

    /**
     * 发送 QQ 单聊（C2C）被动/主动消息。
     */
    public String sendC2cMessage(QqSendMessageParam param) {
        if (param == null || !StringUtils.hasText(param.getTargetId())) {
            throw BusinessException.badRequest("QQ 单聊目标 user_openid 不能为空");
        }
        String endpoint = resolveApiBaseUrl() + "/v2/users/" + param.getTargetId().trim() + "/messages";
        return postMessage(endpoint, param);
    }

    /**
     * 发送 QQ 群聊（Group）被动/主动消息。
     */
    public String sendGroupMessage(QqSendMessageParam param) {
        if (param == null || !StringUtils.hasText(param.getTargetId())) {
            throw BusinessException.badRequest("QQ 群聊目标 group_openid 不能为空");
        }
        String endpoint = resolveApiBaseUrl() + "/v2/groups/" + param.getTargetId().trim() + "/messages";
        return postMessage(endpoint, param);
    }

    /**
     * 按 {@link QqSendMessageParam#getChatScope()} 自动分流至单聊或群聊发消息接口。
     */
    public String sendMessage(QqSendMessageParam param) {
        if (param == null) {
            throw BusinessException.badRequest("QQ 发送消息参数不能为空");
        }
        if (param.getChatScope() == ChannelChatScopeEnum.GROUP) {
            return sendGroupMessage(param);
        }
        return sendC2cMessage(param);
    }

    /**
     * 上传富媒体文件并发送 {@code msg_type=7} 消息：
     * <ul>
     *   <li>{@code file_type=4}、{@code file_name=filename}、{@code srv_send_msg=false}；</li>
     *   <li>公网 {@code https://} 链接优先传 {@code url}（零 JVM 堆内存 Base64 膨胀）；</li>
     *   <li>本地非 HTTPS 开发态降级传 {@code file_data} Base64；</li>
     *   <li>拿到 {@code file_info} 后紧接发送 {@code msg_type=7} 富媒体消息。</li>
     * </ul>
     */
    public String uploadAndSendFile(QqUploadMediaParam param) {
        if (param == null || !StringUtils.hasText(param.getTargetId())) {
            throw BusinessException.badRequest("QQ 上传文件目标 ID 不能为空");
        }
        String safeFilename = StringUtils.hasText(param.getFilename()) ? param.getFilename().trim() : "presentation.pptx";
        int fileType = param.getFileType() > 0 ? param.getFileType() : DEFAULT_FILE_TYPE_GENERIC;

        Map<String, Object> uploadBody = new LinkedHashMap<>(6);
        uploadBody.put("file_type", fileType);
        uploadBody.put("file_name", safeFilename);
        uploadBody.put("srv_send_msg", Boolean.FALSE);

        if (isPublicHttpsUrl(param.getPublicSignedUrl())) {
            uploadBody.put("url", param.getPublicSignedUrl().trim());
        } else if (param.getFileBytes() != null && param.getFileBytes().length > 0) {
            uploadBody.put("file_data", Base64.getEncoder().encodeToString(param.getFileBytes()));
        } else {
            throw BusinessException.badRequest("QQ 富媒体上传缺少有效的公网 HTTPS url 或文件字节数据");
        }

        String pathPrefix = param.getChatScope() == ChannelChatScopeEnum.GROUP ? "/v2/groups/" : "/v2/users/";
        String uploadUrl = resolveApiBaseUrl() + pathPrefix + param.getTargetId().trim() + "/files";

        JsonNode uploadResp = postAuthorizedJson(uploadUrl, uploadBody, "上传 QQ 富媒体文件失败");
        String fileInfo = uploadResp.path("file_info").asText("").trim();
        if (!StringUtils.hasText(fileInfo)) {
            log.warn("QQ 上传富媒体响应缺少 file_info：{}", uploadResp);
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "QQ 富媒体上传未返回 file_info");
        }

        QqSendMessageParam mediaMessage = QqSendMessageParam.builder()
                .chatScope(param.getChatScope())
                .targetId(param.getTargetId())
                .msgType(MSG_TYPE_RICH_MEDIA)
                .content(" ")
                .media(Map.of("file_info", fileInfo))
                .msgId(param.getMsgId())
                .build();
        return sendMessage(mediaMessage);
    }

    /**
     * 判断给定链接是否为可供 QQ 开放平台直接拉取的公网 {@code https://} 地址（排除 {@code localhost} / 回环地址）。
     */
    public static boolean isPublicHttpsUrl(String rawUrl) {
        if (!StringUtils.hasText(rawUrl)) {
            return false;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme())) {
                return false;
            }
            String host = uri.getHost();
            if (!StringUtils.hasText(host)) {
                return false;
            }
            String lower = host.toLowerCase(Locale.ROOT);
            return !lower.equals("localhost")
                    && !lower.equals("127.0.0.1")
                    && !lower.equals("::1")
                    && !lower.endsWith(".local");
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private String postMessage(String endpoint, QqSendMessageParam param) {
        Map<String, Object> body = new LinkedHashMap<>(8);
        body.put("msg_type", param.getMsgType());
        if (param.getContent() != null) {
            body.put("content", param.getContent());
        }
        if (param.getMedia() != null && !param.getMedia().isEmpty()) {
            body.put("media", param.getMedia());
        }
        if (StringUtils.hasText(param.getMsgId())) {
            String msgId = param.getMsgId().trim();
            body.put("msg_id", msgId);
            int seq = param.getMsgSeq() != null && param.getMsgSeq() > 0
                    ? param.getMsgSeq()
                    : nextMsgSeq(msgId);
            body.put("msg_seq", seq);
        }

        try {
            return postAuthorizedJson(endpoint, body, "发送 QQ 消息失败").path("id").asText("");
        } catch (BusinessException e) {
            if (!body.containsKey("msg_id") || Thread.currentThread().isInterrupted()) {
                throw e;
            }
            // QQ 被动回复 msg_id 仅在 5 分钟内有效，长任务完成时剥离 msg_id/msg_seq 降级为主动消息重试一次
            log.warn("QQ 被动回复失败（可能 msg_id 已过期），剥离 msg_id/msg_seq 降级为主动消息重试：url={}, err={}",
                    endpoint, e.getMessage());
            body.remove("msg_id");
            body.remove("msg_seq");
            return postAuthorizedJson(endpoint, body, "发送 QQ 消息失败").path("id").asText("");
        }
    }

    private JsonNode postAuthorizedJson(String url, Map<String, Object> body, String errPrefix) {
        try {
            String json = JsonUtils.toJson(body);
            String token = getAppAccessToken();
            HttpResponse<String> response = sendAuthorizedPost(url, token, json);
            if (response.statusCode() == 401) {
                invalidateAccessToken();
                token = getAppAccessToken();
                response = sendAuthorizedPost(url, token, json);
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("QQ OpenAPI POST 非 2xx：url={}, status={}, body={}",
                        url, response.statusCode(), response.body());
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, errPrefix + "（HTTP " + response.statusCode() + "）");
            }
            if (!StringUtils.hasText(response.body())) {
                return JsonUtils.createObjectNode();
            }
            return JsonUtils.readTree(response.body());
        } catch (BusinessException e) {
            throw e;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, errPrefix + "（请求被中断）", ie);
        } catch (Exception e) {
            log.warn("调用 QQ OpenAPI POST 异常：url={}, error={}", url, e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, errPrefix, e);
        }
    }

    private HttpResponse<String> sendAuthorizedGet(String url, String token) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", AUTH_HEADER_PREFIX + token)
                .header("Accept", "application/json")
                .GET()
                .build();
        return sendWithRetry("qq-bot-gateway", request);
    }

    private HttpResponse<String> sendWithRetry(String opName, HttpRequest request) throws Exception {
        try {
            return retryTemplate.execute(new Retryable<HttpResponse<String>>() {
                @Override
                public HttpResponse<String> execute() throws Throwable {
                    HttpResponse<String> resp = httpClient.send(
                            request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                    if (RetryableExternalHttpException.isRetryableStatus(resp.statusCode())) {
                        throw new RetryableExternalHttpException(
                                resp.statusCode(), opName + " 返回可重试状态码 " + resp.statusCode());
                    }
                    return resp;
                }

                @Override
                public String getName() {
                    return opName;
                }
            });
        } catch (RetryException re) {
            Throwable last = re.getLastException();
            if (last instanceof InterruptedException ie) {
                throw ie;
            }
            if (last instanceof Exception ex) {
                throw ex;
            }
            throw re;
        }
    }

    private HttpResponse<String> sendAuthorizedPost(String url, String token, String jsonBody) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", AUTH_HEADER_PREFIX + token)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private void invalidateAccessToken() {
        this.cachedToken = null;
    }

    String resolveApiBaseUrl() {
        WebAgentProperties.Channel.QqBot cfg = properties.getChannel().getQqBot();
        String base = cfg != null && StringUtils.hasText(cfg.getApiBaseUrl())
                ? cfg.getApiBaseUrl().trim()
                : DEFAULT_API_BASE_URL;
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (cfg != null && cfg.isSandbox() && DEFAULT_API_BASE_URL.equalsIgnoreCase(base)) {
            return SANDBOX_API_BASE_URL;
        }
        return base;
    }

    private static int parseExpiresIn(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return DEFAULT_TOKEN_EXPIRES_SECONDS;
        }
        if (node.isNumber()) {
            int val = node.asInt(DEFAULT_TOKEN_EXPIRES_SECONDS);
            return val > 0 ? val : DEFAULT_TOKEN_EXPIRES_SECONDS;
        }
        try {
            int val = Integer.parseInt(node.asText("").trim());
            return val > 0 ? val : DEFAULT_TOKEN_EXPIRES_SECONDS;
        } catch (NumberFormatException e) {
            return DEFAULT_TOKEN_EXPIRES_SECONDS;
        }
    }

    private static String trimToEmpty(String raw) {
        return raw != null ? raw.trim() : "";
    }
}
