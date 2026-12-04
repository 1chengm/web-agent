package com.mcc.webagent.rpc.http;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.param.GitHubTokenExchangeParam;
import com.mcc.webagent.model.param.OAuthAuthorizeUrlParam;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * GitHub OAuth 2.0 外部 HTTP 防腐层客户端（ACL）。
 * 隔离 GitHub 端点地址、请求头、JSON 载荷拼装与原始响应解析，不向上层泄漏协议细节。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Component
@RequiredArgsConstructor
public class GitHubOAuthHttpClient {

    private static final Logger logger = LoggerFactory.getLogger(GitHubOAuthHttpClient.class);

    private static final String AUTHORIZE_ENDPOINT = "https://github.com/login/oauth/authorize";
    private static final String TOKEN_ENDPOINT = "https://github.com/login/oauth/access_token";
    private static final String USER_ENDPOINT = "https://api.github.com/user";
    private static final String EMAILS_ENDPOINT = "https://api.github.com/user/emails";
    private static final String OAUTH_SCOPE = "read:user user:email";
    private static final String USER_AGENT = "web-agent-oauth/1.0";

    private final WebAgentProperties properties;

    @Qualifier("jackson2ObjectMapper")
    private final ObjectMapper objectMapper;

    @Qualifier("externalHttpClient")
    private final HttpClient httpClient;

    /**
     * 构造 GitHub OAuth 授权跳转地址。
     */
    public String buildAuthorizeUrl(OAuthAuthorizeUrlParam param) {
        return UriComponentsBuilder.fromUriString(AUTHORIZE_ENDPOINT)
                .queryParam("client_id", param.getClientId())
                .queryParam("redirect_uri", param.getRedirectUri())
                .queryParam("scope", OAUTH_SCOPE)
                .queryParam("state", param.getState())
                .encode(StandardCharsets.UTF_8)
                .build()
                .toUriString();
    }

    /**
     * 使用临时授权码换取 GitHub {@code access_token}。
     */
    public String exchangeAccessToken(GitHubTokenExchangeParam param) {
        Map<String, String> payload = new LinkedHashMap<>(4);
        payload.put("client_id", param.getClientId());
        payload.put("client_secret", param.getClientSecret());
        payload.put("code", param.getCode());
        payload.put("redirect_uri", param.getRedirectUri());

        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(TOKEN_ENDPOINT))
                    .timeout(resolveTimeout())
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .header("User-Agent", USER_AGENT)
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(payload), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                logger.warn("GitHub 换取 access_token 返回非 2xx：status={}", response.statusCode());
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "GitHub 授权换取令牌失败");
            }
            JsonNode root = objectMapper.readTree(response.body());
            String error = root.path("error").asText("");
            if (StringUtils.hasText(error)) {
                String desc = root.path("error_description").asText(error);
                logger.warn("GitHub 换取 access_token 失败：error={}, desc={}", error, desc);
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "GitHub 授权失败：" + desc);
            }
            String accessToken = root.path("access_token").asText("");
            if (!StringUtils.hasText(accessToken)) {
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "GitHub 未返回有效访问令牌");
            }
            return accessToken.trim();
        } catch (BusinessException e) {
            throw e;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "GitHub 授权请求被中断", ie);
        } catch (Exception e) {
            logger.error("调用 GitHub access_token 接口异常：{}", e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "连接 GitHub 授权服务失败，请稍后重试", e);
        }
    }

    /**
     * 拉取 GitHub 当前用户基础资料（{@code GET /user}）。
     */
    public Map<String, Object> fetchUser(String accessToken) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(USER_ENDPOINT))
                    .timeout(resolveTimeout())
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", USER_AGENT)
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                logger.warn("GitHub /user 返回非 2xx：status={}", response.statusCode());
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 GitHub 用户资料失败");
            }
            Map<String, Object> parsed = objectMapper.readValue(
                    response.body(), new TypeReference<LinkedHashMap<String, Object>>() {
                    });
            return parsed != null ? parsed : Collections.emptyMap();
        } catch (BusinessException e) {
            throw e;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 GitHub 用户资料被中断", ie);
        } catch (Exception e) {
            logger.error("调用 GitHub /user 接口异常：{}", e.getMessage());
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "获取 GitHub 用户资料失败", e);
        }
    }

    /**
     * 拉取 GitHub 主且已验证邮箱（{@code GET /user/emails}），失败时降级返回 {@code null}。
     */
    public String fetchPrimaryVerifiedEmail(String accessToken) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(EMAILS_ENDPOINT))
                    .timeout(resolveTimeout())
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", USER_AGENT)
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                logger.warn("GitHub /user/emails 返回非 2xx（已回退无邮箱静默注册）：status={}", response.statusCode());
                return null;
            }
            JsonNode array = objectMapper.readTree(response.body());
            if (!array.isArray()) {
                return null;
            }
            for (JsonNode item : array) {
                if (item.path("primary").asBoolean(false) && item.path("verified").asBoolean(false)) {
                    String email = item.path("email").asText("");
                    if (StringUtils.hasText(email)) {
                        return email.trim().toLowerCase(Locale.ROOT);
                    }
                }
            }
            return null;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            logger.warn("调用 GitHub /user/emails 失败（已回退无邮箱静默注册）：{}", e.getMessage());
            return null;
        }
    }

    private Duration resolveTimeout() {
        int seconds = properties != null && properties.getOauth() != null
                ? properties.getOauth().getTimeoutSeconds()
                : 15;
        return Duration.ofSeconds(Math.max(3, seconds));
    }
}
