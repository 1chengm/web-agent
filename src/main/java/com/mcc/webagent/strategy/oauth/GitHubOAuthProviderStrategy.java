package com.mcc.webagent.strategy.oauth;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.OAuthProviderEnum;
import com.mcc.webagent.common.enums.OAuthProviderFamilyEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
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
 * GitHub OAuth 2.0 授权策略实现（{@code provider = GITHUB}）。
 * <p>
 * 负责拼接 {@code scope=read:user user:email} 授权跳转链接，
 * 并在回调阶段依次完成 {@code code -> access_token -> /user + /user/emails} 资料拉取；
 * 支持通过 {@code webagent.oauth.http-proxy} 配置可选 HTTP 代理。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Component
public class GitHubOAuthProviderStrategy implements OAuthProviderStrategy {

    private static final Logger logger = LoggerFactory.getLogger(GitHubOAuthProviderStrategy.class);

    static final String DEFAULT_AUTHORIZE_ENDPOINT = "https://github.com/login/oauth/authorize";
    static final String DEFAULT_TOKEN_ENDPOINT = "https://github.com/login/oauth/access_token";
    static final String DEFAULT_USER_ENDPOINT = "https://api.github.com/user";
    static final String DEFAULT_EMAILS_ENDPOINT = "https://api.github.com/user/emails";
    private static final String OAUTH_SCOPE = "read:user user:email";
    private static final String USER_AGENT = "web-agent-oauth/1.0";

    private final WebAgentProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient customHttpClient;
    private final String authorizeEndpoint;
    private final String tokenEndpoint;
    private final String userEndpoint;
    private final String emailsEndpoint;

    @Autowired
    public GitHubOAuthProviderStrategy(
            WebAgentProperties properties,
            @Qualifier("jackson2ObjectMapper") ObjectMapper objectMapper) {
        this(properties, objectMapper, null,
                DEFAULT_AUTHORIZE_ENDPOINT, DEFAULT_TOKEN_ENDPOINT,
                DEFAULT_USER_ENDPOINT, DEFAULT_EMAILS_ENDPOINT);
    }

    GitHubOAuthProviderStrategy(
            WebAgentProperties properties,
            ObjectMapper objectMapper,
            HttpClient customHttpClient,
            String authorizeEndpoint,
            String tokenEndpoint,
            String userEndpoint,
            String emailsEndpoint) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.customHttpClient = customHttpClient;
        this.authorizeEndpoint = authorizeEndpoint;
        this.tokenEndpoint = tokenEndpoint;
        this.userEndpoint = userEndpoint;
        this.emailsEndpoint = emailsEndpoint;
    }

    @Override
    public OAuthProviderEnum provider() {
        return OAuthProviderEnum.GITHUB;
    }

    @Override
    public OAuthProviderFamilyEnum family() {
        return OAuthProviderFamilyEnum.GITHUB;
    }

    @Override
    public boolean isEnabled() {
        WebAgentProperties.OAuth.Github gh = githubProps();
        return gh != null
                && gh.isEnabled()
                && isNotBlank(gh.getClientId())
                && isNotBlank(gh.getClientSecret())
                && isNotBlank(gh.getRedirectUri());
    }

    @Override
    public String appId() {
        WebAgentProperties.OAuth.Github gh = githubProps();
        return gh != null && gh.getClientId() != null ? gh.getClientId().trim() : "";
    }

    @Override
    public String redirectUri() {
        WebAgentProperties.OAuth.Github gh = githubProps();
        return gh != null && gh.getRedirectUri() != null ? gh.getRedirectUri().trim() : "";
    }

    @Override
    public String buildAuthorizeUrl(String state, String redirectUri) {
        return authorizeEndpoint
                + "?client_id=" + urlEncode(appId())
                + "&redirect_uri=" + urlEncode(redirectUri)
                + "&scope=" + urlEncode(OAUTH_SCOPE)
                + "&state=" + urlEncode(state);
    }

    @Override
    public OAuthUserProfile fetchUserProfile(String code, String redirectUri) {
        if (!isEnabled()) {
            throw BusinessException.of(ErrorCodeEnum.OAUTH_PROVIDER_UNSUPPORTED);
        }
        HttpClient client = resolveHttpClient();
        Duration timeout = resolveTimeout();

        String accessToken = exchangeAccessToken(client, timeout, code, redirectUri);
        Map<String, Object> rawUser = fetchGitHubUser(client, timeout, accessToken);

        Object rawId = rawUser.get("id");
        if (rawId == null || String.valueOf(rawId).isBlank()) {
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "GitHub 用户信息缺少唯一 ID");
        }
        String providerUserId = String.valueOf(rawId).trim();
        String login = asTrimmedString(rawUser.get("login"));
        String name = asTrimmedString(rawUser.get("name"));
        String avatarUrl = asTrimmedString(rawUser.get("avatar_url"));

        String verifiedEmail = fetchPrimaryVerifiedEmail(client, timeout, accessToken);
        boolean emailVerified = verifiedEmail != null && !verifiedEmail.isBlank();

        return OAuthUserProfile.builder()
                .providerFamily(family())
                .provider(provider())
                .providerAppId(appId())
                .providerUserId(providerUserId)
                .unionId(null)
                .username(login)
                .nickname(name != null ? name : login)
                .avatarUrl(avatarUrl)
                .email(emailVerified ? verifiedEmail : null)
                .emailVerified(emailVerified)
                .rawProfile(rawUser)
                .build();
    }

    private String exchangeAccessToken(HttpClient client, Duration timeout, String code, String redirectUri) {
        WebAgentProperties.OAuth.Github gh = githubProps();
        Map<String, String> bodyMap = new LinkedHashMap<>(4);
        bodyMap.put("client_id", gh.getClientId().trim());
        bodyMap.put("client_secret", gh.getClientSecret().trim());
        bodyMap.put("code", code.trim());
        bodyMap.put("redirect_uri", redirectUri);

        try {
            String requestJson = objectMapper.writeValueAsString(bodyMap);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(tokenEndpoint))
                    .timeout(timeout)
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .header("User-Agent", USER_AGENT)
                    .POST(HttpRequest.BodyPublishers.ofString(requestJson, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                logger.warn("GitHub 换取 access_token 返回非 2xx：status={}, body={}",
                        response.statusCode(), truncate(response.body(), 200));
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "GitHub 授权换取令牌失败");
            }
            JsonNode root = objectMapper.readTree(response.body());
            String error = root.path("error").asText("");
            if (!error.isBlank()) {
                String desc = root.path("error_description").asText(error);
                logger.warn("GitHub 换取 access_token 失败：error={}, desc={}", error, desc);
                throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "GitHub 授权失败：" + desc);
            }
            String accessToken = root.path("access_token").asText("");
            if (accessToken.isBlank()) {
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

    private Map<String, Object> fetchGitHubUser(HttpClient client, Duration timeout, String accessToken) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(userEndpoint))
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", USER_AGENT)
                    .GET()
                    .build();

            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                logger.warn("GitHub /user 返回非 2xx：status={}, body={}",
                        response.statusCode(), truncate(response.body(), 200));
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

    private String fetchPrimaryVerifiedEmail(HttpClient client, Duration timeout, String accessToken) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(emailsEndpoint))
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", USER_AGENT)
                    .GET()
                    .build();

            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                logger.warn("GitHub /user/emails 返回非 2xx（已回退无邮箱静默注册）：status={}", response.statusCode());
                return null;
            }
            JsonNode array = objectMapper.readTree(response.body());
            if (!array.isArray()) {
                return null;
            }
            for (JsonNode item : array) {
                boolean primary = item.path("primary").asBoolean(false);
                boolean verified = item.path("verified").asBoolean(false);
                String email = item.path("email").asText("");
                if (primary && verified && !email.isBlank()) {
                    return email.trim().toLowerCase(Locale.ROOT);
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

    HttpClient resolveHttpClient() {
        if (customHttpClient != null) {
            return customHttpClient;
        }
        Duration timeout = resolveTimeout();
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER);
        String proxyUrl = properties != null && properties.getOauth() != null
                ? properties.getOauth().getHttpProxy()
                : null;
        if (isNotBlank(proxyUrl)) {
            URI proxyUri = URI.create(proxyUrl.trim());
            if (proxyUri.getHost() != null && proxyUri.getPort() > 0) {
                builder.proxy(ProxySelector.of(new InetSocketAddress(proxyUri.getHost(), proxyUri.getPort())));
            }
        }
        return builder.build();
    }

    private Duration resolveTimeout() {
        int seconds = properties != null && properties.getOauth() != null
                ? properties.getOauth().getTimeoutSeconds()
                : 15;
        return Duration.ofSeconds(Math.max(3, seconds));
    }

    private WebAgentProperties.OAuth.Github githubProps() {
        return properties != null && properties.getOauth() != null
                ? properties.getOauth().getGithub()
                : null;
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value != null ? value : "", StandardCharsets.UTF_8)
                .replace("+", "%20");
    }

    private static boolean isNotBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String asTrimmedString(Object value) {
        if (value == null) {
            return null;
        }
        String str = String.valueOf(value).trim();
        return str.isEmpty() ? null : str;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
