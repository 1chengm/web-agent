package com.mcc.webagent.rpc.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.param.QqSendMessageParam;
import com.mcc.webagent.model.param.QqUploadMediaParam;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * QQ 开放平台机器人 OpenAPI v2 纯出站防腐层客户端（ACL，严禁依赖任何 {@code service.*}）：
 * <ul>
 *   <li>{@code getAppAccessToken}：优先命中 Redis 缓存（无 Redis 降级内存缓存），按 {@code expires_in - 120s} 续期；</li>
 *   <li>{@code getGatewayUrl}：严格使用 {@code Authorization: QQBot <token>}；</li>
 *   <li>{@code nextMsgSeq}：通过 Redis {@code INCR channel:qq:msgseq:{msgId}}（TTL 3600s，无 Redis 降级原子计数）递增序号；</li>
 *   <li>{@code uploadAndSendFile}：{@code file_type=4} + {@code file_name} + {@code srv_send_msg=false}，
 *       公网 {@code https://} 优先走 {@code url} 零堆膨胀，本地开发态降级 {@code file_data} Base64，再发 {@code msg_type=7}。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Component
@RequiredArgsConstructor
public class QqBotHttpClient {

    private static final Logger logger = LoggerFactory.getLogger(QqBotHttpClient.class);

    private static final String DEFAULT_TOKEN_URL = "https://bots.qq.com/app/getAppAccessToken";
    private static final String DEFAULT_API_BASE_URL = "https://api.sgroup.qq.com";
    private static final String SANDBOX_API_BASE_URL = "https://sandbox.api.sgroup.qq.com";
    private static final String AUTH_HEADER_PREFIX = "QQBot ";
    private static final int DEFAULT_TOKEN_EXPIRES_SECONDS = 7200;
    private static final int TOKEN_REFRESH_LEAD_SECONDS = 120;
    private static final int MIN_TOKEN_CACHE_SECONDS = 60;
    private static final int MSG_SEQ_TTL_SECONDS = 3600;
    private static final int LOCAL_SEQ_MAP_CAP = 10_000;
    private static final int MSG_TYPE_RICH_MEDIA = 7;
    private static final int DEFAULT_FILE_TYPE_GENERIC = 4;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);

    private final WebAgentProperties properties;

    @Qualifier("externalHttpClient")
    private final HttpClient httpClient;

    @Qualifier("jackson2ObjectMapper")
    private final ObjectMapper objectMapper;

    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;

    private final ConcurrentHashMap<String, AtomicInteger> localMsgSeqMap = new ConcurrentHashMap<>(64);
    private volatile String localCachedToken;
    private volatile long localTokenExpiresAtEpochSec;

    /**
     * 获取 QQ 开放平台应用级 {@code access_token}（优先读 Redis 缓存，未命中则向官方鉴权接口换取并缓存）。
     */
    public String getAppAccessToken() {
        WebAgentProperties.Channel.QqBot cfg = properties.getChannel().getQqBot();
        String appId = trimToEmpty(cfg != null ? cfg.getAppId() : null);
        String clientSecret = trimToEmpty(cfg != null ? cfg.getClientSecret() : null);
        if (!StringUtils.hasText(appId) || !StringUtils.hasText(clientSecret)) {
            throw BusinessException.of(ErrorCodeEnum.CHANNEL_UNSUPPORTED, "QQ 机器人未配置 appId 或 clientSecret");
        }

        String redisKey = RedisKeyConstant.buildChannelAccessTokenKey(ChannelTypeEnum.QQ_BOT.getCode(), appId);
        StringRedisTemplate redis = getRedisOrNull();
        if (redis != null) {
            try {
                ValueOperations<String, String> ops = redis.opsForValue();
                if (ops != null) {
                    String cached = ops.get(redisKey);
                    if (StringUtils.hasText(cached)) {
                        return cached.trim();
                    }
                }
            } catch (Exception e) {
                logger.warn("读取 QQ access_token Redis 缓存失败，降级直连刷新：{}", e.getMessage());
            }
        } else if (StringUtils.hasText(localCachedToken)
                && Instant.now().getEpochSecond() < localTokenExpiresAtEpochSec) {
            return localCachedToken;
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
                            objectMapper.writeValueAsString(payload), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                logger.warn("获取 QQ access_token 返回非 2xx：status={}, body={}", response.statusCode(), response.body());
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 QQ Bot 访问令牌失败");
            }

            JsonNode root = objectMapper.readTree(response.body());
            String token = root.path("access_token").asText("").trim();
            if (!StringUtils.hasText(token)) {
                logger.warn("QQ getAppAccessToken 未返回有效 access_token：body={}", response.body());
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "QQ Bot 未返回有效访问令牌");
            }
            int expiresIn = parseExpiresIn(root.path("expires_in"));
            int cacheTtl = Math.max(MIN_TOKEN_CACHE_SECONDS, expiresIn - TOKEN_REFRESH_LEAD_SECONDS);

            if (redis != null) {
                try {
                    ValueOperations<String, String> ops = redis.opsForValue();
                    if (ops != null) {
                        ops.set(redisKey, token, Duration.ofSeconds(cacheTtl));
                    }
                } catch (Exception e) {
                    logger.warn("写入 QQ access_token Redis 缓存失败：{}", e.getMessage());
                }
            }
            this.localCachedToken = token;
            this.localTokenExpiresAtEpochSec = Instant.now().getEpochSecond() + cacheTtl;
            return token;
        } catch (BusinessException e) {
            throw e;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 QQ Bot 访问令牌被中断", ie);
        } catch (Exception e) {
            logger.warn("调用 QQ getAppAccessToken 接口异常：{}", e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "连接 QQ 鉴权服务失败", e);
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
                logger.warn("调用 QQ GET /gateway 返回非 2xx：status={}, body={}", response.statusCode(), response.body());
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 QQ Gateway 地址失败");
            }
            JsonNode root = objectMapper.readTree(response.body());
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
            logger.warn("调用 QQ GET /gateway 异常：{}", e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 QQ Gateway 地址失败", e);
        }
    }

    /**
     * 按 {@code msg_id} 生成严格递增的被动回复序号 {@code msg_seq}：
     * 优先使用 Redis {@code INCR channel:qq:msgseq:{msgId}}（首次设 3600s TTL），无 Redis 时自动降级本地原子计数。
     */
    public int nextMsgSeq(String msgId) {
        if (!StringUtils.hasText(msgId)) {
            return 1;
        }
        String normalizedId = msgId.trim();
        StringRedisTemplate redis = getRedisOrNull();
        if (redis != null) {
            try {
                ValueOperations<String, String> ops = redis.opsForValue();
                if (ops != null) {
                    String key = RedisKeyConstant.buildQqMsgSeqKey(normalizedId);
                    Long seq = ops.increment(key);
                    if (seq != null && seq == 1L) {
                        redis.expire(key, Duration.ofSeconds(MSG_SEQ_TTL_SECONDS));
                    }
                    if (seq != null && seq > 0L) {
                        return seq.intValue();
                    }
                }
            } catch (Exception e) {
                logger.warn("Redis 递增 QQ msg_seq 失败，降级本地原子计数：{}", e.getMessage());
            }
        }
        if (localMsgSeqMap.size() > LOCAL_SEQ_MAP_CAP) {
            localMsgSeqMap.clear();
        }
        return localMsgSeqMap.computeIfAbsent(normalizedId, ignored -> new AtomicInteger(0)).incrementAndGet();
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
            logger.warn("QQ 上传富媒体响应缺少 file_info：{}", uploadResp);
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

        JsonNode resp = postAuthorizedJson(endpoint, body, "发送 QQ 消息失败");
        return resp.path("id").asText("");
    }

    private JsonNode postAuthorizedJson(String url, Map<String, Object> body, String errPrefix) {
        try {
            String json = objectMapper.writeValueAsString(body);
            String token = getAppAccessToken();
            HttpResponse<String> response = sendAuthorizedPost(url, token, json);
            if (response.statusCode() == 401) {
                invalidateAccessToken();
                token = getAppAccessToken();
                response = sendAuthorizedPost(url, token, json);
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                logger.warn("QQ OpenAPI POST 非 2xx：url={}, status={}, body={}",
                        url, response.statusCode(), response.body());
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, errPrefix + "（HTTP " + response.statusCode() + "）");
            }
            if (!StringUtils.hasText(response.body())) {
                return objectMapper.createObjectNode();
            }
            return objectMapper.readTree(response.body());
        } catch (BusinessException e) {
            throw e;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, errPrefix + "（请求被中断）", ie);
        } catch (Exception e) {
            logger.warn("调用 QQ OpenAPI POST 异常：url={}, error={}", url, e.getMessage());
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
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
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
        this.localCachedToken = null;
        this.localTokenExpiresAtEpochSec = 0L;
        WebAgentProperties.Channel.QqBot cfg = properties.getChannel().getQqBot();
        String appId = trimToEmpty(cfg != null ? cfg.getAppId() : null);
        StringRedisTemplate redis = getRedisOrNull();
        if (redis != null && StringUtils.hasText(appId)) {
            try {
                redis.delete(RedisKeyConstant.buildChannelAccessTokenKey(ChannelTypeEnum.QQ_BOT.getCode(), appId));
            } catch (Exception ignored) {
                // 缓存失效失败忽略
            }
        }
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

    private StringRedisTemplate getRedisOrNull() {
        return redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null;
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
