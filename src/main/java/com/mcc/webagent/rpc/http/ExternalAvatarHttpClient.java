package com.mcc.webagent.rpc.http;

import com.mcc.webagent.common.constant.FileConstant;
import com.mcc.webagent.common.util.PublicUrlGuardUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.core.retry.Retryable;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 外部头像图片 SSRF 安全拉取防腐层客户端（ACL）。
 * 单一职责：在严格 HTTPS + 公网地址校验、手控重定向与体积/超时上限下下载外链图片字节流，
 * 不感知也不依赖任何本地文件存储或业务服务。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ExternalAvatarHttpClient {

    private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);
    private static final int MAX_REDIRECTS = 3;
    private static final Map<String, String> ALLOWED_MIME_TO_EXT = Map.of(
            "image/png", "png",
            "image/jpeg", "jpg",
            "image/jpg", "jpg",
            "image/gif", "gif",
            "image/webp", "webp");

    @Qualifier("externalHttpClient")
    private final HttpClient httpClient;

    @Qualifier("externalHttpRetryTemplate")
    private final RetryTemplate retryTemplate;

    /**
     * 安全下载后的外链图片数据载体。
     */
    public record RemoteImage(byte[] bytes, String contentType, String extension) {
    }

    /**
     * 安全下载外链 HTTPS 图片；任一校验或网络失败均记录 warn 并返回 {@link Optional#empty()}。
     */
    public Optional<RemoteImage> fetchImage(String externalUrl) {
        if (!StringUtils.hasText(externalUrl)) {
            return Optional.empty();
        }
        String trimmedUrl = externalUrl.trim();
        try {
            URI currentUri = validatePublicHttpsUri(trimmedUrl);
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(currentUri)
                        .timeout(READ_TIMEOUT)
                        .header("User-Agent", "web-agent-avatar-fetcher/1.0")
                        .header("Accept", "image/png,image/jpeg,image/webp,image/gif,*/*;q=0.5")
                        .GET()
                        .build();
                HttpResponse<InputStream> response = sendHopWithRetry(req);
                int status = response.statusCode();

                if (status >= 300 && status < 400) {
                    try (InputStream ignored = response.body()) {
                        String location = response.headers().firstValue("Location").orElse("");
                        if (!StringUtils.hasText(location) || hop == MAX_REDIRECTS) {
                            log.warn("外链头像重定向非法或超限：url={}", trimmedUrl);
                            return Optional.empty();
                        }
                        currentUri = validatePublicHttpsUri(currentUri.resolve(location).toString());
                    }
                    continue;
                }

                try (InputStream bodyStream = response.body()) {
                    if (status < 200 || status >= 300) {
                        log.warn("外链头像返回非 2xx（status={}）：url={}", status, trimmedUrl);
                        return Optional.empty();
                    }
                    long declaredLen = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
                    if (declaredLen > FileConstant.AVATAR_MAX_BYTES) {
                        log.warn("外链头像声明体积超限（{} bytes）：url={}", declaredLen, trimmedUrl);
                        return Optional.empty();
                    }
                    String mime = response.headers().firstValue("Content-Type")
                            .map(v -> v.split(";")[0].trim().toLowerCase(Locale.ROOT))
                            .orElse("");
                    String ext = ALLOWED_MIME_TO_EXT.get(mime);
                    if (ext == null || bodyStream == null) {
                        log.warn("外链头像 Content-Type 不受支持（{}）：url={}", mime, trimmedUrl);
                        return Optional.empty();
                    }
                    byte[] bytes = bodyStream.readNBytes((int) FileConstant.AVATAR_MAX_BYTES + 1);
                    if (bytes.length == 0 || bytes.length > FileConstant.AVATAR_MAX_BYTES) {
                        log.warn("外链头像内容为空或超过 5MB 上限：url={}", trimmedUrl);
                        return Optional.empty();
                    }
                    return Optional.of(new RemoteImage(bytes, mime, ext));
                }
            }
            return Optional.empty();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            log.warn("外链头像拉取被中断：url={}", trimmedUrl);
            return Optional.empty();
        } catch (Exception e) {
            log.warn("外链头像安全拉取失败：url={}, reason={}", trimmedUrl, e.getMessage());
            return Optional.empty();
        }
    }

    private HttpResponse<InputStream> sendHopWithRetry(HttpRequest req) throws Exception {
        try {
            return retryTemplate.execute(new Retryable<HttpResponse<InputStream>>() {
                @Override
                public HttpResponse<InputStream> execute() throws Throwable {
                    HttpResponse<InputStream> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofInputStream());
                    if (RetryableExternalHttpException.isRetryableStatus(resp.statusCode())) {
                        try (InputStream ignored = resp.body()) {
                            // 释放连接后再抛出以触发指数退避重试
                        }
                        throw new RetryableExternalHttpException(
                                resp.statusCode(), "外链头像返回可重试状态码 " + resp.statusCode());
                    }
                    return resp;
                }

                @Override
                public String getName() {
                    return "external-avatar-fetch";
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

    /**
     * 校验 URL 仅允许公网 {@code https://} 主机，拦截本地、回环、私网、链路本地（含云元数据）及保留网段。
     */
    static URI validatePublicHttpsUri(String rawUrl) {
        return PublicUrlGuardUtils.validatePublicHttpsUri(rawUrl, "头像拉取");
    }
}
