package com.mcc.webagent.common.util;

import com.mcc.webagent.config.WebAgentProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 纯 JDK AES-256-GCM 敏感凭据加解密与脱敏工具：
 * 优先使用 {@code webagent.security.crypto-secret}，未单独配置时基于 {@code webagent.jwt.secret}
 * 做独立域分离 SHA-256 派生（启动期打印 WARN 提示生产独立配置）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Component
@Slf4j
public class AesGcmCryptoUtils {

    private static final String ALGORITHM = "AES";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_LENGTH_BYTES = 12;
    private static final int TAG_LENGTH_BITS = 128;
    private static final String DOMAIN_SEPARATOR = "web-agent::provider-api-key::aes-256-gcm::v1::";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final SecretKeySpec keySpec;

    public AesGcmCryptoUtils(WebAgentProperties properties) {
        this.keySpec = deriveKey(properties);
    }

    /**
     * 加密结果（Base64 密文 + Base64 12 字节随机 IV）。
     */
    public record EncryptedPayload(String ciphertext, String iv) {
    }

    /**
     * 使用 AES-256-GCM 与 12 字节随机 IV 加密明文。
     */
    public EncryptedPayload encrypt(String plaintext) {
        if (plaintext == null) {
            throw new IllegalArgumentException("待加密明文不能为 null");
        }
        try {
            byte[] iv = new byte[IV_LENGTH_BYTES];
            SECURE_RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            byte[] cipherBytes = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return new EncryptedPayload(
                    Base64.getEncoder().encodeToString(cipherBytes),
                    Base64.getEncoder().encodeToString(iv));
        } catch (Exception e) {
            throw new IllegalStateException("AES-GCM 加密失败", e);
        }
    }

    /**
     * 使用 AES-256-GCM 解密密文；密文或 IV 遭篡改时抛出 {@link IllegalStateException}。
     */
    public String decrypt(String ciphertextBase64, String ivBase64) {
        if (!StringUtils.hasText(ciphertextBase64) || !StringUtils.hasText(ivBase64)) {
            throw new IllegalArgumentException("密文或 IV 不能为空");
        }
        try {
            byte[] cipherBytes = Base64.getDecoder().decode(ciphertextBase64);
            byte[] iv = Base64.getDecoder().decode(ivBase64);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            byte[] plainBytes = cipher.doFinal(cipherBytes);
            return new String(plainBytes, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("AES-GCM 解密失败或密文已损坏", e);
        }
    }

    /**
     * 生成 API Key 安全脱敏串（如 {@code sk-****a1b2}），绝不泄露主体字符。
     */
    public static String maskApiKey(String rawKey) {
        if (!StringUtils.hasText(rawKey)) {
            return "****";
        }
        String trimmed = rawKey.trim();
        int len = trimmed.length();
        if (len <= 6) {
            return "****";
        }
        if (len <= 10) {
            return trimmed.substring(0, 2) + "****" + trimmed.substring(len - 2);
        }
        String prefix = trimmed.startsWith("sk-") ? "sk-" : trimmed.substring(0, 3);
        String suffix = trimmed.substring(len - 4);
        return prefix + "****" + suffix;
    }

    private SecretKeySpec deriveKey(WebAgentProperties properties) {
        String configuredSecret = properties != null && properties.getSecurity() != null
                ? properties.getSecurity().getCryptoSecret()
                : null;
        String seed;
        if (StringUtils.hasText(configuredSecret)) {
            seed = DOMAIN_SEPARATOR + "dedicated::" + configuredSecret.trim();
        } else {
            String jwtSecret = properties != null && properties.getJwt() != null
                    ? properties.getJwt().getSecret()
                    : null;
            if (StringUtils.hasText(jwtSecret)) {
                log.warn("未单独配置 webagent.security.crypto-secret（WEBAGENT_CRYPTO_SECRET），已基于 jwt.secret 域分离派生 AES-256 密钥；建议生产环境独立配置随机 32+ 字节密钥");
                seed = DOMAIN_SEPARATOR + "jwt-fallback::" + jwtSecret.trim();
            } else {
                log.warn("未配置 webagent.security.crypto-secret 与 jwt.secret，使用开发兜底派生密钥（切勿用于生产）");
                seed = DOMAIN_SEPARATOR + "dev-only-default-seed";
            }
        }
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] keyBytes = sha256.digest(seed.getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(keyBytes, ALGORITHM);
        } catch (Exception e) {
            throw new IllegalStateException("初始化 AES-256 密钥失败", e);
        }
    }
}
