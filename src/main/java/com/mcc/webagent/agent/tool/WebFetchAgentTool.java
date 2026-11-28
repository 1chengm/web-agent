package com.mcc.webagent.agent.tool;

import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 带 SSRF 防护的受控网页原文抓取工具（{@code web_fetch}）：
 * <ul>
 *   <li>仅允许公网 {@code http://} / {@code https://} URL，严格拦截回环地址、内网保留段、链路本地地址与云元数据地址</li>
 *   <li>手工校验重定向链路（最多 4 跳），避免通过 302 跳转到内网服务</li>
 *   <li>自动清洗 HTML 中的 script/style/注释标签，输出标题与可读纯文本摘要供模型精准参考</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-11-28
 */
public class WebFetchAgentTool implements AgentTool {

    public static final String TOOL_NAME = "web_fetch";

    private static final int DEFAULT_MAX_CHARS = 12_000;
    private static final int MAX_ALLOWED_CHARS = 24_000;
    private static final int MAX_RESPONSE_BYTES = 1_500_000;
    private static final int MAX_REDIRECTS = 4;
    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private static final Pattern TITLE_PATTERN = Pattern.compile(
            "<title[^>]*>(.*?)</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern NOISE_TAG_PATTERN = Pattern.compile(
            "<(script|style|noscript|svg|iframe|template)[^>]*>.*?</\\1>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern COMMENT_PATTERN = Pattern.compile("<!--.*?-->", Pattern.DOTALL);
    private static final Pattern BLOCK_BREAK_PATTERN = Pattern.compile(
            "</?(p|div|section|article|main|header|footer|h[1-6]|li|tr|br|hr|blockquote|pre)[^>]*>",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ANY_TAG_PATTERN = Pattern.compile("<[^>]+>");

    private final HttpClient httpClient;

    public WebFetchAgentTool() {
        this(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
    }

    public WebFetchAgentTool(HttpClient httpClient) {
        this.httpClient = httpClient;
    }

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public String getDescription() {
        return "抓取指定公网网页（http/https）的正文内容，自动清洗 HTML 标签并提取标题与纯文本，适用于阅读参考链接、技术文档或网页内容。";
    }

    @Override
    public Map<String, Object> getParameters() {
        Map<String, Object> props = new LinkedHashMap<>(4);
        props.put("url", Map.of(
                "type", "string",
                "description", "要抓取的完整公网 http:// 或 https:// URL"));
        props.put("maxChars", Map.of(
                "type", "integer",
                "description", "返回正文最大字符数（可选，默认 12000，上限 24000）"));
        return Map.of(
                "type", "object",
                "properties", props,
                "required", List.of("url"));
    }

    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        return Mono.fromCallable(() -> {
            Map<String, Object> input = param != null && param.getInput() != null
                    ? param.getInput()
                    : Collections.emptyMap();
            Object rawUrl = input.get("url");
            String url = rawUrl != null ? String.valueOf(rawUrl).trim() : "";
            int maxChars = parseMaxChars(input.get("maxChars"));
            return fetchUrl(url, maxChars);
        }).subscribeOn(Schedulers.boundedElastic());
    }

    ToolResultBlock fetchUrl(String rawUrl, int maxChars) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return ToolResultBlock.error("url 参数不能为空");
        }
        try {
            URI currentUri = parseAndValidatePublicUri(rawUrl);
            HttpResponse<byte[]> response = null;
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(currentUri)
                        .timeout(TIMEOUT)
                        .header("User-Agent", "Mozilla/5.0 (compatible; EpsilonWebFetch/1.0)")
                        .header("Accept", "text/html,application/xhtml+xml,text/plain,application/json;q=0.9,*/*;q=0.5")
                        .GET()
                        .build();
                response = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
                int status = response.statusCode();
                if (status >= 300 && status < 400) {
                    String location = response.headers().firstValue("Location").orElse("");
                    if (location.isBlank()) {
                        break;
                    }
                    if (hop == MAX_REDIRECTS) {
                        return ToolResultBlock.error("网页重定向次数过多（超过 " + MAX_REDIRECTS + " 次）");
                    }
                    currentUri = parseAndValidatePublicUri(currentUri.resolve(location).toString());
                    continue;
                }
                break;
            }
            if (response == null) {
                return ToolResultBlock.error("抓取网页失败：未收到响应");
            }
            int status = response.statusCode();
            if (status >= 400) {
                return ToolResultBlock.error("抓取网页失败：HTTP " + status + "（" + currentUri + "）");
            }

            byte[] rawBytes = response.body() != null ? response.body() : new byte[0];
            int usableLen = Math.min(rawBytes.length, MAX_RESPONSE_BYTES);
            String body = new String(rawBytes, 0, usableLen, StandardCharsets.UTF_8);
            String contentType = response.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);

            String formatted = extractReadableContent(currentUri.toString(), contentType, body, maxChars);
            return ToolResultBlock.text(formatted);
        } catch (IllegalArgumentException e) {
            return ToolResultBlock.error("URL 校验未通过：" + e.getMessage());
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return ToolResultBlock.error("网页抓取已中断");
        } catch (Exception e) {
            return ToolResultBlock.error("抓取网页异常：" + e.getMessage());
        }
    }

    static URI parseAndValidatePublicUri(String rawUrl) {
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("URL 格式非法");
        }
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("仅支持 http:// 或 https:// 协议");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("URL 缺少有效主机名");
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
                throw new IllegalArgumentException("域名无法解析：" + host);
            }
            for (InetAddress addr : addresses) {
                if (isBlockedAddress(addr)) {
                    throw new IllegalArgumentException("禁止访问内网、回环或保留网段地址：" + host);
                }
            }
        } catch (IllegalArgumentException iae) {
            throw iae;
        } catch (Exception e) {
            throw new IllegalArgumentException("主机名解析失败：" + host);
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
            // 100.64.0.0/10 (CGNAT), 0.0.0.0/8, 169.254.0.0/16 (cloud metadata)
            if (b0 == 0 || (b0 == 100 && b1 >= 64 && b1 <= 127) || (b0 == 169 && b1 == 254)) {
                return true;
            }
        } else if (bytes.length == 16) {
            int b0 = bytes[0] & 0xFF;
            // fc00::/7 Unique Local Address (ULA)
            if ((b0 & 0xFE) == 0xFC) {
                return true;
            }
        }
        return false;
    }

    static String extractReadableContent(String url, String contentType, String body, int maxChars) {
        String title = "";
        String text;
        boolean looksHtml = contentType.contains("html")
                || body.contains("<html")
                || body.contains("<HTML")
                || body.contains("<body")
                || body.contains("<BODY");
        if (looksHtml) {
            Matcher tm = TITLE_PATTERN.matcher(body);
            if (tm.find()) {
                title = decodeHtmlEntities(ANY_TAG_PATTERN.matcher(tm.group(1)).replaceAll("")).trim();
            }
            String cleaned = COMMENT_PATTERN.matcher(body).replaceAll(" ");
            cleaned = NOISE_TAG_PATTERN.matcher(cleaned).replaceAll(" ");
            cleaned = BLOCK_BREAK_PATTERN.matcher(cleaned).replaceAll("\n");
            cleaned = ANY_TAG_PATTERN.matcher(cleaned).replaceAll(" ");
            cleaned = decodeHtmlEntities(cleaned);
            text = normalizeWhitespace(cleaned);
        } else {
            text = normalizeWhitespace(body);
        }

        boolean truncated = false;
        if (text.length() > maxChars) {
            text = text.substring(0, maxChars);
            truncated = true;
        }

        StringBuilder out = new StringBuilder(text.length() + 160);
        out.append("URL: ").append(url).append('\n');
        if (!title.isBlank()) {
            out.append("Title: ").append(title).append('\n');
        }
        out.append('\n').append(text);
        if (truncated) {
            out.append("\n\n[正文已按上限 ").append(maxChars).append(" 字截断]");
        }
        return out.toString();
    }

    private static String normalizeWhitespace(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String[] lines = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        StringBuilder sb = new StringBuilder(raw.length());
        int emptyStreak = 0;
        for (String line : lines) {
            String trimmed = line.replaceAll("[ \\t\\f\\u00A0]+", " ").trim();
            if (trimmed.isEmpty()) {
                emptyStreak++;
                if (emptyStreak <= 1 && !sb.isEmpty()) {
                    sb.append('\n');
                }
            } else {
                emptyStreak = 0;
                sb.append(trimmed).append('\n');
            }
        }
        return sb.toString().trim();
    }

    private static String decodeHtmlEntities(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        return input
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'");
    }

    private static int parseMaxChars(Object raw) {
        if (raw instanceof Number n) {
            return Math.max(500, Math.min(MAX_ALLOWED_CHARS, n.intValue()));
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Math.max(500, Math.min(MAX_ALLOWED_CHARS, Integer.parseInt(s.trim())));
            } catch (NumberFormatException ignored) {
                return DEFAULT_MAX_CHARS;
            }
        }
        return DEFAULT_MAX_CHARS;
    }
}
