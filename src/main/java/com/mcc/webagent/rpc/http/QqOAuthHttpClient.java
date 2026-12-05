package com.mcc.webagent.rpc.http;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.param.OAuthAuthorizeUrlParam;
import com.mcc.webagent.model.param.QqTokenExchangeParam;
import com.mcc.webagent.model.param.QqUserInfoParam;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.core.retry.Retryable;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * QQ 互联（QQ Connect）OAuth 2.0 外部 HTTP 防腐层客户端（ACL）。
 * 隔离 QQ 互联授权端点、{@code fmt=json} / JSONP / 表单响应兼容解析与错误码转换，不向上层泄漏协议细节。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class QqOAuthHttpClient {

    private static final String AUTHORIZE_ENDPOINT = "https://graph.qq.com/oauth2.0/authorize";
    private static final String TOKEN_ENDPOINT = "https://graph.qq.com/oauth2.0/token";
    private static final String ME_ENDPOINT = "https://graph.qq.com/oauth2.0/me";
    private static final String USER_INFO_ENDPOINT = "https://graph.qq.com/user/get_user_info";
    private static final String OAUTH_SCOPE = "get_user_info";
    private static final String USER_AGENT = "web-agent-oauth/1.0";

    private final WebAgentProperties properties;

    @Qualifier("jackson2ObjectMapper")
    private final ObjectMapper objectMapper;

    @Qualifier("externalHttpClient")
    private final HttpClient httpClient;

    @Qualifier("externalHttpRetryTemplate")
    private final RetryTemplate retryTemplate;

    /**
     * QQ 互联 {@code /oauth2.0/me} 返回的身份标识载体。
     */
    public record QqOpenIdInfo(String openId, String unionId) {
    }

    /**
     * 构造 QQ 互联 OAuth 2.0 授权跳转地址。
     */
    public String buildAuthorizeUrl(OAuthAuthorizeUrlParam param) {
        return UriComponentsBuilder.fromUriString(AUTHORIZE_ENDPOINT)
                .queryParam("response_type", "code")
                .queryParam("client_id", encodeParam(param.getClientId()))
                .queryParam("redirect_uri", encodeParam(param.getRedirectUri()))
                .queryParam("state", encodeParam(param.getState()))
                .queryParam("scope", encodeParam(OAUTH_SCOPE))
                .build(true)
                .toUriString();
    }

    /**
     * 使用临时授权码换取 QQ 互联 {@code access_token}（兼容 JSON、JSONP 与表单编码响应）。
     */
    public String exchangeAccessToken(QqTokenExchangeParam param) {
        String url = UriComponentsBuilder.fromUriString(TOKEN_ENDPOINT)
                .queryParam("grant_type", "authorization_code")
                .queryParam("client_id", encodeParam(param.getClientId()))
                .queryParam("client_secret", encodeParam(param.getClientSecret()))
                .queryParam("code", encodeParam(param.getCode()))
                .queryParam("redirect_uri", encodeParam(param.getRedirectUri()))
                .queryParam("fmt", "json")
                .build(true)
                .toUriString();

        try {
            HttpResponse<String> response = sendGet("qq-oauth-token", url);
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("QQ 互联换取 access_token 返回非 2xx：status={}", response.statusCode());
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "QQ 授权换取令牌失败");
            }
            String body = response.body() != null ? response.body().trim() : "";
            if (!StringUtils.hasText(body)) {
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "QQ 互联未返回有效访问令牌");
            }

            if (looksLikeJsonOrJsonp(body)) {
                JsonNode root = parseQqJsonNode(body);
                assertNoQqOAuthError(root, "QQ 授权失败");
                String accessToken = root.path("access_token").asText("");
                if (!StringUtils.hasText(accessToken)) {
                    throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "QQ 互联未返回有效访问令牌");
                }
                return accessToken.trim();
            }

            Map<String, String> formParams = parseFormUrlEncoded(body);
            String accessToken = formParams.get("access_token");
            if (!StringUtils.hasText(accessToken)) {
                log.warn("QQ 互联 token 响应缺少 access_token");
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "QQ 互联未返回有效访问令牌");
            }
            return accessToken.trim();
        } catch (BusinessException e) {
            throw e;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "QQ 授权请求被中断", ie);
        } catch (Exception e) {
            log.error("调用 QQ 互联 access_token 接口异常：{}", e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "连接 QQ 互联授权服务失败，请稍后重试", e);
        }
    }

    /**
     * 调用 {@code GET /oauth2.0/me} 获取用户 {@code openid}（仅在显式开启 UnionID 权限时附加 {@code unionid=1}）。
     */
    public QqOpenIdInfo fetchOpenId(String accessToken, boolean unionIdEnabled) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(ME_ENDPOINT)
                .queryParam("access_token", encodeParam(accessToken))
                .queryParam("fmt", "json");
        if (unionIdEnabled) {
            builder.queryParam("unionid", "1");
        }
        String url = builder.build(true).toUriString();

        try {
            HttpResponse<String> response = sendGet("qq-oauth-me", url);
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("QQ 互联 /oauth2.0/me 返回非 2xx：status={}", response.statusCode());
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 QQ 用户身份标识失败");
            }
            JsonNode root = parseQqJsonNode(response.body());
            assertNoQqOAuthError(root, "获取 QQ 用户身份标识失败");

            String openId = root.path("openid").asText("").trim();
            if (!StringUtils.hasText(openId)) {
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "QQ 互联未返回有效 openid");
            }
            String unionId = root.path("unionid").asText("").trim();
            return new QqOpenIdInfo(openId, StringUtils.hasText(unionId) ? unionId : null);
        } catch (BusinessException e) {
            throw e;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 QQ 用户身份标识被中断", ie);
        } catch (Exception e) {
            log.error("调用 QQ 互联 /oauth2.0/me 接口异常：{}", e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 QQ 用户身份标识失败", e);
        }
    }

    /**
     * 调用 {@code GET /user/get_user_info} 拉取 QQ 用户昵称与头像等基础资料。
     */
    public Map<String, Object> fetchUserInfo(QqUserInfoParam param) {
        String url = UriComponentsBuilder.fromUriString(USER_INFO_ENDPOINT)
                .queryParam("access_token", encodeParam(param.getAccessToken()))
                .queryParam("oauth_consumer_key", encodeParam(param.getAppId()))
                .queryParam("openid", encodeParam(param.getOpenId()))
                .build(true)
                .toUriString();

        try {
            HttpResponse<String> response = sendGet("qq-oauth-userinfo", url);
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("QQ 互联 get_user_info 返回非 2xx：status={}", response.statusCode());
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 QQ 用户资料失败");
            }
            JsonNode root = parseQqJsonNode(response.body());
            int ret = root.path("ret").asInt(-1);
            if (ret != 0) {
                String msg = root.path("msg").asText("未知错误");
                log.warn("QQ 互联 get_user_info 返回失败：ret={}, msg={}", ret, msg);
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 QQ 用户资料失败：" + msg);
            }
            Map<String, Object> parsed = objectMapper.convertValue(
                    root, new TypeReference<LinkedHashMap<String, Object>>() {
                    });
            return parsed != null ? parsed : Collections.emptyMap();
        } catch (BusinessException e) {
            throw e;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 QQ 用户资料被中断", ie);
        } catch (Exception e) {
            log.error("调用 QQ 互联 get_user_info 接口异常：{}", e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 QQ 用户资料失败", e);
        }
    }

    private HttpResponse<String> sendGet(String opName, String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(resolveTimeout())
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .GET()
                .build();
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

    private JsonNode parseQqJsonNode(String rawBody) throws Exception {
        String payload = unwrapJsonp(rawBody);
        return objectMapper.readTree(payload);
    }

    private static boolean looksLikeJsonOrJsonp(String body) {
        return body.startsWith("{") || body.startsWith("callback(");
    }

    private static String unwrapJsonp(String rawBody) {
        if (rawBody == null) {
            return "{}";
        }
        String trimmed = rawBody.trim();
        if (trimmed.startsWith("callback(")) {
            int start = trimmed.indexOf('{');
            int end = trimmed.lastIndexOf('}');
            if (start >= 0 && end > start) {
                return trimmed.substring(start, end + 1);
            }
        }
        return trimmed;
    }

    private static void assertNoQqOAuthError(JsonNode root, String fallbackPrefix) {
        if (root.has("error") && !root.path("error").isNull()) {
            String error = root.path("error").asText("");
            if (StringUtils.hasText(error)) {
                String desc = root.path("error_description").asText(error);
                log.warn("QQ 互联接口返回错误：error={}, desc={}", error, desc);
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, fallbackPrefix + "：" + desc);
            }
        }
    }

    private static Map<String, String> parseFormUrlEncoded(String body) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String pair : body.split("&")) {
            int idx = pair.indexOf('=');
            if (idx > 0) {
                String key = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
                String value = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
                result.put(key, value);
            }
        }
        return result;
    }

    private static String encodeParam(String value) {
        if (value == null) {
            return "";
        }
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private Duration resolveTimeout() {
        int seconds = properties != null && properties.getOauth() != null
                ? properties.getOauth().getTimeoutSeconds()
                : 15;
        return Duration.ofSeconds(Math.max(3, seconds));
    }
}
