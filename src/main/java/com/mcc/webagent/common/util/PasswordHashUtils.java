package com.mcc.webagent.common.util;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * 基于 JDK 21 原生加盐 {@code PBKDF2WithHmacSHA256} 的密码哈希与常数时间校验工具类。
 * <p>
 * 存储格式：{@code $pbkdf2-sha256$120000$<base64Salt>$<base64Hash>}
 *
 * @author web-agent
 * @since 2026-12-04
 */
public final class PasswordHashUtils {

    public static final String SCHEME = "pbkdf2-sha256";
    public static final int DEFAULT_ITERATIONS = 120_000;
    public static final int SALT_BYTES = 16;
    public static final int KEY_BITS = 256;

    private static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final int MIN_ITERATIONS = 10_000;
    private static final int MAX_ITERATIONS = 1_000_000;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private PasswordHashUtils() {
    }

    /**
     * 对明文密码生成带 16 字节随机盐、120,000 次迭代的 PBKDF2-HMAC-SHA256 哈希串。
     *
     * @param rawPassword 明文密码
     * @return 格式化后的密码哈希字符串
     */
    public static String hash(String rawPassword) {
        if (rawPassword == null || rawPassword.isEmpty()) {
            throw new IllegalArgumentException("Password must not be null or empty");
        }
        byte[] salt = new byte[SALT_BYTES];
        SECURE_RANDOM.nextBytes(salt);
        byte[] derived = pbkdf2(rawPassword.toCharArray(), salt, DEFAULT_ITERATIONS, KEY_BITS);
        try {
            String saltB64 = Base64.getEncoder().encodeToString(salt);
            String hashB64 = Base64.getEncoder().encodeToString(derived);
            return "$" + SCHEME + "$" + DEFAULT_ITERATIONS + "$" + saltB64 + "$" + hashB64;
        } finally {
            Arrays.fill(derived, (byte) 0);
        }
    }

    /**
     * 使用常数时间比对（{@link MessageDigest#isEqual(byte[], byte[])}）校验明文密码与存储哈希是否匹配。
     *
     * @param rawPassword 明文密码
     * @param storedHash  数据库存储的哈希字符串
     * @return 匹配返回 {@code true}
     */
    public static boolean verify(String rawPassword, String storedHash) {
        if (rawPassword == null || rawPassword.isEmpty() || storedHash == null || storedHash.isBlank()) {
            return false;
        }
        String[] parts = storedHash.split("\\$");
        // 格式 "$pbkdf2-sha256$120000$<salt>$<hash>" 按 "$" 拆分后共 5 段，parts[0] 为空串
        if (parts.length != 5 || !parts[0].isEmpty() || !SCHEME.equals(parts[1])) {
            return false;
        }
        int iterations;
        try {
            iterations = Integer.parseInt(parts[2]);
        } catch (NumberFormatException e) {
            return false;
        }
        if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
            return false;
        }
        byte[] salt;
        byte[] expectedHash;
        try {
            salt = Base64.getDecoder().decode(parts[3]);
            expectedHash = Base64.getDecoder().decode(parts[4]);
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (salt.length == 0 || expectedHash.length == 0) {
            return false;
        }
        byte[] actualHash = pbkdf2(rawPassword.toCharArray(), salt, iterations, expectedHash.length * 8);
        try {
            return MessageDigest.isEqual(actualHash, expectedHash);
        } finally {
            Arrays.fill(actualHash, (byte) 0);
        }
    }

    private static byte[] pbkdf2(char[] password, byte[] salt, int iterations, int keyBits) {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, keyBits);
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(ALGORITHM);
            return factory.generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2WithHmacSHA256 哈希计算失败", e);
        } finally {
            spec.clearPassword();
            Arrays.fill(password, '\0');
        }
    }
}
