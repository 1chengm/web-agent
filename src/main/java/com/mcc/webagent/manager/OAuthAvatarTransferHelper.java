package com.mcc.webagent.manager;

import com.mcc.webagent.common.constant.FileConstant;
import com.mcc.webagent.common.enums.FileSceneEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.vo.FileUploadVO;
import com.mcc.webagent.service.FileStorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;

/**
 * 第三方 OAuth 头像 SSRF 安全下载并转存至 MinIO 助手组件。
 * <p>
 * 安全护栏：
 * <ul>
 *   <li>严格限定 {@code https://} 协议</li>
 *   <li>DNS 解析校验拦截回环、私网、链路本地、多播及云元数据网段</li>
 *   <li>禁止自动重定向，手工逐跳二次校验重定向目标（最多 3 跳）</li>
 *   <li>5 秒连接/读取超时，流式严格截断单文件不超过 5 MB</li>
 *   <li>严格校验合法图片 Content-Type，任何失败均记录 warn 并优雅回退原始外链 URL</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Component
public class OAuthAvatarTransferHelper {

    private static final Logger logger = LoggerFactory.getLogger(OAuthAvatarTransferHelper.class);

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);
    private static final int MAX_REDIRECTS = 3;
    private static final int BUFFER_SIZE = 8192;

    private static final Map<String, String> ALLOWED_IMAGE_MIME_TO_EXT = Map.of(
            "image/png", "png",
            "image/jpeg", "jpg",
            "image/jpg", "jpg",
            "image/gif", "gif",
            "image/webp", "webp");

    private final FileStorageService fileStorageService;
    private final WebAgentProperties properties;
    private final HttpClient customHttpClient;

    @Autowired
    public OAuthAvatarTransferHelper(
            FileStorageService fileStorageService,
            WebAgentProperties properties) {
        this(fileStorageService, properties, null);
    }

    OAuthAvatarTransferHelper(
            FileStorageService fileStorageService,
            WebAgentProperties properties,
            HttpClient customHttpClient) {
        this.fileStorageService = fileStorageService;
        this.properties = properties;
        this.customHttpClient = customHttpClient;
    }

    /**
     * 下载第三方 HTTPS 头像并转存至 MinIO；若对象存储不可用或下载/校验失败，优雅回退原始外链 URL。
     *
     * @param externalAvatarUrl 第三方平台返回的头像 URL
     * @return 转存后的本平台 MinIO URL，或回退后的原始 URL
     */
    public String transferOrFallback(String externalAvatarUrl) {
        if (externalAvatarUrl == null || externalAvatarUrl.isBlank()) {
            return null;
        }
        String trimmedUrl = externalAvatarUrl.trim();
        if (fileStorageService == null || !fileStorageService.isAvailable()) {
            return trimmedUrl;
        }
        try {
            URI currentUri = parseAndValidateHttpsUri(trimmedUrl);
            HttpClient client = resolveHttpClient();
            HttpResponse<InputStream> response = null;
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(currentUri)
                        .timeout(READ_TIMEOUT)
                        .header("User-Agent", "web-agent-avatar-fetcher/1.0")
                        .header("Accept", "image/png,image/jpeg,image/webp,image/gif,*/*;q=0.5")
                        .GET()
                        .build();
                response = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
                int status = response.statusCode();
                if (status >= 300 && status < 400) {
                    closeQuietly(response.body());
                    String location = response.headers().firstValue("Location").orElse("");
                    if (location.isBlank() || hop == MAX_REDIRECTS) {
                        logger.warn("OAuth 头像下载重定向非法或次数过多，回退外链：url={}", trimmedUrl);
                        return trimmedUrl;
                    }
                    currentUri = parseAndValidateHttpsUri(currentUri.resolve(location).toString());
                    continue;
                }
                break;
            }
            if (response == null) {
                return trimmedUrl;
            }
            try (InputStream bodyStream = response.body()) {
                int status = response.statusCode();
                if (status < 200 || status >= 300) {
                    logger.warn("OAuth 头像下载返回非 2xx（status={}），回退外链：url={}", status, trimmedUrl);
                    return trimmedUrl;
                }
                long declaredLength = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
                if (declaredLength > FileConstant.AVATAR_MAX_BYTES) {
                    logger.warn("OAuth 头像 Content-Length 超过 5MB（{}），回退外链", declaredLength);
                    return trimmedUrl;
                }
                String rawContentType = response.headers().firstValue("Content-Type").orElse("");
                String normalizedMime = normalizeMime(rawContentType);
                String extension = ALLOWED_IMAGE_MIME_TO_EXT.get(normalizedMime);
                if (extension == null) {
                    logger.warn("OAuth 头像 Content-Type 不受支持（{}），回退外链：url={}", rawContentType, trimmedUrl);
                    return trimmedUrl;
                }
                byte[] imageBytes = readBounded(bodyStream, FileConstant.AVATAR_MAX_BYTES);
                if (imageBytes == null || imageBytes.length == 0) {
                    logger.warn("OAuth 头像内容为空或超过 5MB 上限，回退外链：url={}", trimmedUrl);
                    return trimmedUrl;
                }
                FileUploadVO uploaded = fileStorageService.uploadBytes(
                        FileSceneEnum.AVATAR.name(),
                        imageBytes,
                        normalizedMime,
                        extension,
                        "oauth-avatar." + extension);
                if (uploaded != null && uploaded.getUrl() != null && !uploaded.getUrl().isBlank()) {
                    return uploaded.getUrl();
                }
                return trimmedUrl;
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            logger.warn("OAuth 头像转存被中断，回退外链：url={}", trimmedUrl);
            return trimmedUrl;
        } catch (Exception e) {
            logger.warn("OAuth 头像转存 MinIO 失败，回退外链：url={}, reason={}", trimmedUrl, e.getMessage());
            return trimmedUrl;
        }
    }

    static URI parseAndValidateHttpsUri(String rawUrl) {
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("头像 URL 格式非法");
        }
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        if (!"https".equals(scheme)) {
            throw new IllegalArgumentException("头像转存仅允许 https 协议");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("头像 URL 缺少有效主机名");
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);
        if ("localhost".equals(lowerHost)
                || lowerHost.endsWith(".localhost")
                || lowerHost.endsWith(".local")
                || lowerHost.endsWith(".internal")
                || "metadata.google.internal".equals(lowerHost)) {
            throw new IllegalArgumentException("禁止访问本地或内网保留域名：" + host);
        }
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) {
                throw new IllegalArgumentException("头像主机无法解析：" + host);
            }
            for (InetAddress addr : addresses) {
                if (isBlockedAddress(addr)) {
                    throw new IllegalArgumentException("禁止访问回环、私网或保留网段地址：" + host);
                }
            }
        } catch (IllegalArgumentException iae) {
            throw iae;
        } catch (Exception e) {
            throw new IllegalArgumentException("头像主机 DNS 解析失败：" + host);
        }
        return uri;
    }

    static boolean isBlockedAddress(InetAddress addr) {
        if (addr == null) {
            return true;
        }
        if (addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = addr.getAddress();
        if (bytes.length == 4) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            if (b0 == 0 || (b0 == 100 && b1 >= 64 && b1 <= 127) || (b0 == 169 && b1 == 254)) {
                return true;
            }
        } else if (bytes.length == 16) {
            int b0 = bytes[0] & 0xFF;
            if ((b0 & 0xFE) == 0xFC) {
                return true;
            }
        }
        return false;
    }

    private HttpClient resolveHttpClient() {
        if (customHttpClient != null) {
            return customHttpClient;
        }
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER);
        String proxyUrl = properties != null && properties.getOauth() != null
                ? properties.getOauth().getHttpProxy()
                : null;
        if (proxyUrl != null && !proxyUrl.isBlank()) {
            try {
                URI proxyUri = URI.create(proxyUrl.trim());
                if (proxyUri.getHost() != null && proxyUri.getPort() > 0) {
                    builder.proxy(ProxySelector.of(new InetSocketAddress(proxyUri.getHost(), proxyUri.getPort())));
                }
            } catch (Exception ignored) {
                // 代理格式非法时忽略代理直连
            }
        }
        return builder.build();
    }

    private static byte[] readBounded(InputStream in, long maxBytes) throws IOException {
        if (in == null) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(64 * 1024, (int) maxBytes));
        byte[] buf = new byte[BUFFER_SIZE];
        long total = 0L;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                return null;
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static String normalizeMime(String rawContentType) {
        if (rawContentType == null || rawContentType.isBlank()) {
            return "";
        }
        return rawContentType.split(";")[0].trim().toLowerCase(Locale.ROOT);
    }

    private static void closeQuietly(InputStream in) {
        if (in != null) {
            try {
                in.close();
            } catch (IOException ignored) {
                // ignore
            }
        }
    }
}
