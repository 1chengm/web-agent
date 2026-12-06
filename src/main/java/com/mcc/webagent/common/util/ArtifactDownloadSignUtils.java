package com.mcc.webagent.common.util;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * 产物公开免登下载链接无状态 HMAC-SHA256 签名与常量时间验签工具类。
 * <p>
 * 密钥解析优先级：
 * <ol>
 *   <li>优先使用显式配置的 {@code webagent.channel.download-sign-secret}；</li>
 *   <li>若未配置，则对 {@code "artifact-download:" + jwtEffectiveSecretRaw} 计算 SHA-256 派生独立子密钥，
 *       实现密码学域分离并彻底规避空密钥异常。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-12-05
 */
public final class ArtifactDownloadSignUtils {

    private static final String DOMAIN_SEPARATION_PREFIX = "artifact-download:";
    private static final String SIGN_PAYLOAD_PREFIX = "artifact:";
    private static final String HMAC_SHA256_ALGORITHM = "HmacSHA256";
    private static final String SHA256_ALGORITHM = "SHA-256";
    private static final String PUBLIC_DOWNLOAD_PATH_TEMPLATE = "/api/artifacts/%d/public-download/%d/%s/%s";
    private static final Pattern SAFE_ASCII_FILENAME_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,40}$");
    private static final Pattern SAFE_EXT_PATTERN = Pattern.compile("^\\.[A-Za-z0-9]{1,8}$");

    private ArtifactDownloadSignUtils() {
    }

    /**
     * 解析实际生效的 HMAC 签名密钥（独立配置优先，未配置时基于 JWT 原始有效密钥做域分离派生）。
     *
     * @param configuredDownloadSecret 显式配置的 {@code webagent.channel.download-sign-secret}
     * @param jwtEffectiveSecretRaw    {@link JwtUtils#getEffectiveSecretRaw()} 返回的非空有效密钥
     * @return 非空有效签名密钥字符串
     */
    public static String resolveEffectiveSecret(String configuredDownloadSecret, String jwtEffectiveSecretRaw) {
        if (configuredDownloadSecret != null && !configuredDownloadSecret.isBlank()) {
            return configuredDownloadSecret.trim();
        }
        String base = jwtEffectiveSecretRaw != null ? jwtEffectiveSecretRaw : "";
        byte[] digest = sha256((DOMAIN_SEPARATION_PREFIX + base).getBytes(StandardCharsets.UTF_8));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    }

    /**
     * 对产物下载凭证 {@code "artifact:{artifactId}:{expiresAtEpochSec}"} 计算 Base64URL（无填充）HMAC-SHA256 签名。
     *
     * @param artifactId        产物主键 ID
     * @param expiresAtEpochSec 过期时间戳（UTC 秒）
     * @param secret            非空签名密钥
     * @return Base64URL 无填充签名字符串
     */
    public static String sign(long artifactId, long expiresAtEpochSec, String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("Artifact download signing secret must not be blank");
        }
        String payload = SIGN_PAYLOAD_PREFIX + artifactId + ":" + expiresAtEpochSec;
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256_ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_SHA256_ALGORITHM));
            byte[] signatureBytes = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(signatureBytes);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("计算产物下载 HMAC-SHA256 签名失败", e);
        }
    }

    /**
     * 使用当前系统时钟校验签名有效性及过期时间（常量时间字节比对防时序攻击）。
     */
    public static boolean verify(long artifactId, long expiresAtEpochSec, String signature, String secret) {
        return verify(artifactId, expiresAtEpochSec, signature, secret, Instant.now().getEpochSecond());
    }

    /**
     * 校验签名有效性及过期时间（常量时间 {@link MessageDigest#isEqual} 比对）。
     *
     * @param artifactId        产物主键 ID
     * @param expiresAtEpochSec 过期时间戳（UTC 秒）
     * @param signature         待校验签名
     * @param secret            有效签名密钥
     * @param nowEpochSec       当前时间戳（UTC 秒）
     * @return 未过期且签名完全匹配时返回 {@code true}
     */
    public static boolean verify(
            long artifactId,
            long expiresAtEpochSec,
            String signature,
            String secret,
            long nowEpochSec) {
        if (artifactId <= 0L
                || expiresAtEpochSec <= nowEpochSec
                || signature == null
                || signature.isBlank()
                || secret == null
                || secret.isBlank()) {
            return false;
        }
        String expected = sign(artifactId, expiresAtEpochSec, secret);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signature.trim().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 构造零查询参数的纯路径公开签名下载完整 URL（{@code /api/artifacts/{id}/public-download/{exp}/{sig}/{filename}}），
     * 确保 URL 严格以简洁 ASCII 文件名结尾（如 {@code ppt-42.pptx}）：
     * <ul>
     *   <li>避免中文经百分号编码暴涨为超长 {@code %E4%B8%89...} 链接，也避免 QQ 富媒体抓取器将未解码的 {@code %XX} 直接展示为卡片文件名；</li>
     *   <li>真实中文文件名仍由服务端响应头 {@code Content-Disposition: attachment; filename*=UTF-8''...} 与飞书 multipart 上传完整保留。</li>
     * </ul>
     *
     * @param publicBaseUrl 对外站点根地址（如 {@code https://www.epsilon.beauty}）
     * @param artifactId    产物主键 ID
     * @param pathFilename  建议文件名（若含非 ASCII 字符或超长则自动收敛为 {@code ppt-{artifactId}.{ext}}）
     * @param ttlSeconds    有效时长（秒）
     * @param secret        有效签名密钥
     * @return 严格以纯 ASCII {@code /{filename}} 结尾的简短签名下载 URL
     */
    public static String buildPublicDownloadUrl(
            String publicBaseUrl,
            long artifactId,
            String pathFilename,
            long ttlSeconds,
            String secret) {
        long safeTtl = Math.max(60L, ttlSeconds);
        long exp = Instant.now().getEpochSecond() + safeTtl;
        String sig = sign(artifactId, exp, secret);
        String urlSafeName = resolveUrlSafePathFilename(artifactId, pathFilename);
        String base = publicBaseUrl != null ? publicBaseUrl.trim() : "";
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + String.format(PUBLIC_DOWNLOAD_PATH_TEMPLATE, artifactId, exp, sig, urlSafeName);
    }

    /**
     * 将下载链接末段文件名收敛为简洁安全的纯 ASCII 形式：
     * 已是简短 ASCII 文件名（如 {@code Q3-Report.pptx}）直接保留；含中文或特殊字符时收敛为 {@code ppt-{artifactId}{ext}}。
     */
    public static String resolveUrlSafePathFilename(long artifactId, String rawFilename) {
        String trimmed = rawFilename != null ? rawFilename.trim() : "";
        if (SAFE_ASCII_FILENAME_PATTERN.matcher(trimmed).matches() && !trimmed.contains("..")) {
            return trimmed;
        }
        String ext = ".pptx";
        int dot = trimmed.lastIndexOf('.');
        if (dot > 0 && dot < trimmed.length() - 1) {
            String candidate = trimmed.substring(dot);
            if (SAFE_EXT_PATTERN.matcher(candidate).matches()) {
                ext = candidate;
            }
        }
        return "ppt-" + artifactId + ext;
    }

    private static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance(SHA256_ALGORITHM).digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256 算法", e);
        }
    }
}
