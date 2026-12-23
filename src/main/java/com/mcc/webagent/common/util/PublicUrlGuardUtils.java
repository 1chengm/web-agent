package com.mcc.webagent.common.util;

import com.mcc.webagent.common.enums.ModelProtocolEnum;
import org.springframework.util.StringUtils;

import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;

/**
 * 公共公网 HTTPS + SSRF 安全校验与模型供应商 Base URL 归一化工具：
 * 供外链头像拉取（{@code ExternalAvatarHttpClient}）与自定义模型供应商（{@code UserModelProviderServiceImpl}）共同复用。
 * 全程强制公网 {@code https://}，严格拦截回环、私网、链路本地（含云元数据 {@code 169.254.169.254}）、CGNAT 与 IPv6 ULA。
 *
 * @author web-agent
 * @since 2026-12-23
 */
public final class PublicUrlGuardUtils {

    private static final String[] OPENAI_TRAILING_PATHS = {
            "/chat/completions",
            "/completions",
            "/responses"
    };

    private static final String[] ANTHROPIC_TRAILING_PATHS = {
            "/v1/messages",
            "/messages"
    };

    private PublicUrlGuardUtils() {
    }

    /**
     * 校验 URL 仅允许公网 {@code https://} 主机，拦截本地、回环、私网、链路本地、CGNAT 及保留网段。
     *
     * @param rawUrl  原始 URL 字符串
     * @param context 错误提示上下文前缀（如“头像拉取”或“模型供应商 API 地址”）
     * @return 合法的公网 HTTPS {@link URI}
     */
    public static URI validatePublicHttpsUri(String rawUrl, String context) {
        String prefix = StringUtils.hasText(context) ? context : "外部地址";
        if (!StringUtils.hasText(rawUrl)) {
            throw new IllegalArgumentException(prefix + "不能为空");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(prefix + "格式不合法");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException(prefix + "仅允许 https 协议");
        }
        if (StringUtils.hasText(uri.getUserInfo())) {
            throw new IllegalArgumentException(prefix + "不允许携带内嵌凭据信息");
        }
        String host = uri.getHost();
        if (!StringUtils.hasText(host)) {
            throw new IllegalArgumentException(prefix + "缺少有效主机名");
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);
        if ("localhost".equals(lowerHost)
                || lowerHost.endsWith(".localhost")
                || lowerHost.endsWith(".local")
                || lowerHost.endsWith(".internal")) {
            throw new IllegalArgumentException("禁止访问本地或内网保留域名：" + host);
        }
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) {
                throw new IllegalArgumentException("主机 DNS 无法解析：" + host);
            }
            for (InetAddress addr : addresses) {
                if (isBlockedAddress(addr)) {
                    throw new IllegalArgumentException("禁止访问回环、私网或保留网段地址：" + host);
                }
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("主机 DNS 解析失败：" + host);
        }
        return uri;
    }

    /**
     * 仅做地址本身是否为内网/回环/链路本地/CGNAT/IPv6 ULA 判定（纯计算，便于单测）。
     */
    public static boolean isBlockedAddress(InetAddress addr) {
        if (addr == null) {
            return true;
        }
        byte[] ip = addr.getAddress();
        boolean cgnatOrZero = ip.length == 4
                && ((ip[0] & 0xFF) == 0
                || ((ip[0] & 0xFF) == 100 && (ip[1] & 0xFF) >= 64 && (ip[1] & 0xFF) <= 127));
        boolean ipv6Ula = ip.length == 16 && ((ip[0] & 0xFE) == 0xFC);
        return addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isMulticastAddress()
                || cgnatOrZero
                || ipv6Ula;
    }

    /**
     * 归一化自定义模型供应商 Base URL：
     * <ul>
     *   <li>去除首尾空白及多余尾斜杠；</li>
     *   <li>去除用户误贴的端点子路径（如 OpenAI 的 {@code /chat/completions}，Anthropic 的 {@code /v1/messages} 或 {@code /messages}）。</li>
     * </ul>
     */
    public static String normalizeProviderBaseUrl(ModelProtocolEnum protocol, String rawUrl) {
        if (!StringUtils.hasText(rawUrl)) {
            return "";
        }
        String url = stripTrailingSlashes(rawUrl.trim());
        String lower = url.toLowerCase(Locale.ROOT);
        String[] suffixes = protocol == ModelProtocolEnum.ANTHROPIC
                ? ANTHROPIC_TRAILING_PATHS
                : OPENAI_TRAILING_PATHS;
        for (String suffix : suffixes) {
            if (lower.endsWith(suffix)) {
                url = stripTrailingSlashes(url.substring(0, url.length() - suffix.length()));
                break;
            }
        }
        return url;
    }

    private static String stripTrailingSlashes(String url) {
        String res = url;
        while (res.endsWith("/")) {
            res = res.substring(0, res.length() - 1);
        }
        return res;
    }
}
