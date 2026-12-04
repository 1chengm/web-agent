package com.mcc.webagent.common.util;

import jakarta.servlet.http.HttpServletRequest;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * 真实客户端 IP 提取与安全清洗工具类（配合 {@code server.forward-headers-strategy: native}）。
 * <p>
 * 仅当直连对端地址为回环或私网代理（如本机/容器内 Nginx）时，回退读取 {@code X-Real-IP} /
 * {@code X-Forwarded-For} 首个有效 IP；外网直连场景直接使用 {@link HttpServletRequest#getRemoteAddr()}
 * 防止客户端伪造请求头绕过 IP 频控。
 *
 * @author web-agent
 * @since 2026-12-04
 */
public final class ClientIpUtils {

    private static final String HEADER_X_REAL_IP = "X-Real-IP";
    private static final String HEADER_X_FORWARDED_FOR = "X-Forwarded-For";
    private static final String UNKNOWN = "unknown";
    private static final int MAX_IP_KEY_LENGTH = 64;

    private ClientIpUtils() {
    }

    /**
     * 提取并清洗可用于 Redis 限流键的客户端 IP。
     *
     * @param request HTTP 请求对象
     * @return 清洗后的客户端 IP，无法解析时返回 {@code "unknown"}
     */
    public static String extractClientIp(HttpServletRequest request) {
        if (request == null) {
            return UNKNOWN;
        }
        String remoteAddr = normalizeRawIp(request.getRemoteAddr());
        if (remoteAddr.isEmpty() || isTrustedProxyAddress(remoteAddr)) {
            String forwarded = firstForwardedIp(request.getHeader(HEADER_X_FORWARDED_FOR));
            if (!forwarded.isEmpty()) {
                return sanitizeForRedisKey(forwarded);
            }
            String realIp = normalizeRawIp(request.getHeader(HEADER_X_REAL_IP));
            if (!realIp.isEmpty()) {
                return sanitizeForRedisKey(realIp);
            }
        }
        return remoteAddr.isEmpty() ? UNKNOWN : sanitizeForRedisKey(remoteAddr);
    }

    private static String firstForwardedIp(String header) {
        if (header == null || header.isBlank()) {
            return "";
        }
        for (String part : header.split(",")) {
            String candidate = normalizeRawIp(part);
            if (!candidate.isEmpty() && !UNKNOWN.equalsIgnoreCase(candidate)) {
                return candidate;
            }
        }
        return "";
    }

    private static String normalizeRawIp(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || UNKNOWN.equalsIgnoreCase(trimmed)) {
            return "";
        }
        // 剥离带方括号的 IPv6 地址（如 [::1]:12345）
        if (trimmed.startsWith("[")) {
            int close = trimmed.indexOf(']');
            if (close > 1) {
                trimmed = trimmed.substring(1, close);
            }
        }
        return trimmed;
    }

    private static boolean isTrustedProxyAddress(String ip) {
        try {
            InetAddress addr = InetAddress.getByName(ip);
            return addr.isLoopbackAddress()
                    || addr.isSiteLocalAddress()
                    || addr.isLinkLocalAddress()
                    || addr.isAnyLocalAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }

    static String sanitizeForRedisKey(String ip) {
        if (ip == null || ip.isBlank()) {
            return UNKNOWN;
        }
        StringBuilder sb = new StringBuilder(Math.min(ip.length(), MAX_IP_KEY_LENGTH));
        for (int i = 0; i < ip.length() && sb.length() < MAX_IP_KEY_LENGTH; i++) {
            char c = ip.charAt(i);
            if ((c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F')
                    || c == '.'
                    || c == ':') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.isEmpty() ? UNKNOWN : sb.toString();
    }
}
