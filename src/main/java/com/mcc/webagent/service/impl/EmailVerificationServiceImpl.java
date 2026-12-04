package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.MailPurposeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.vo.EmailCodeSendVO;
import com.mcc.webagent.service.EmailVerificationService;
import com.mcc.webagent.strategy.mail.MailMessage;
import com.mcc.webagent.strategy.mail.MailSenderExecutor;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 基于 Redis 哈希 + Lua 原子脚本的邮箱验证码发送、风控限流与一次性消费校验服务实现。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Service
@RequiredArgsConstructor
public class EmailVerificationServiceImpl implements EmailVerificationService {

    private static final Logger logger = LoggerFactory.getLogger(EmailVerificationServiceImpl.class);

    private static final DateTimeFormatter DAILY_FORMATTER = DateTimeFormatter.BASIC_ISO_DATE;
    private static final Pattern SIX_DIGIT_PATTERN = Pattern.compile("^\\d{6}$");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Duration DAILY_COUNTER_TTL = Duration.ofHours(25);

    static final String HASH_FIELD_CODE_HASH = "codeHash";
    static final String HASH_FIELD_ATTEMPTS = "attempts";

    /**
     * 原子校验验证码 Lua 脚本：
     * <ul>
     *   <li>{@code 1}：哈希匹配，立即删除（一次性消费）并返回成功</li>
     *   <li>{@code -1}：验证码不存在或已过期</li>
     *   <li>{@code -2}：错误次数达到上限，立即删除并返回超限</li>
     *   <li>{@code 0}：验证码不匹配，已原子累加错误次数</li>
     * </ul>
     */
    static final DefaultRedisScript<Long> VERIFY_AND_CONSUME_SCRIPT = new DefaultRedisScript<>(
            "local stored = redis.call('HGET', KEYS[1], 'codeHash') "
                    + "if not stored then return -1 end "
                    + "if stored == ARGV[1] then "
                    + "  redis.call('DEL', KEYS[1]) "
                    + "  return 1 "
                    + "end "
                    + "local attempts = redis.call('HINCRBY', KEYS[1], 'attempts', 1) "
                    + "if attempts >= tonumber(ARGV[2]) then "
                    + "  redis.call('DEL', KEYS[1]) "
                    + "  return -2 "
                    + "end "
                    + "return 0",
            Long.class);

    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final MailSenderExecutor mailSenderExecutor;
    private final WebAgentProperties properties;

    @Override
    public EmailCodeSendVO sendCode(MailPurposeEnum purpose, String normalizedEmail, String clientIp) {
        if (purpose == null || normalizedEmail == null || normalizedEmail.isBlank()) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "邮箱或验证码场景不能为空");
        }
        StringRedisTemplate redis = requireRedis();
        WebAgentProperties.Mail mailProps = properties.getMail();

        int ttlSeconds = Math.max(60, mailProps.getCodeTtlSeconds());
        int cooldownSeconds = Math.max(1, mailProps.getCooldownSeconds());
        int dailyEmailLimit = Math.max(1, mailProps.getDailyEmailLimit());
        int dailyIpLimit = Math.max(1, mailProps.getDailyIpLimit());

        String today = LocalDate.now().format(DAILY_FORMATTER);
        String safeIp = (clientIp == null || clientIp.isBlank()) ? "unknown" : clientIp.trim();
        String dailyEmailKey = RedisKeyConstant.buildEmailDailyKey(today, normalizedEmail);
        String dailyIpKey = RedisKeyConstant.buildIpDailyKey(today, safeIp);
        String cooldownKey = RedisKeyConstant.buildEmailCooldownKey(purpose.name(), normalizedEmail);
        String codeKey = RedisKeyConstant.buildEmailCodeKey(purpose.name(), normalizedEmail);

        if (readLongCounter(redis, dailyEmailKey) >= dailyEmailLimit) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_CODE_LIMIT_EXCEEDED, "该邮箱今日验证码发送次数已达上限");
        }
        if (readLongCounter(redis, dailyIpKey) >= dailyIpLimit) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_CODE_LIMIT_EXCEEDED, "当前 IP 今日验证码发送次数已达上限");
        }

        Boolean acquiredCooldown = redis.opsForValue()
                .setIfAbsent(cooldownKey, "1", Duration.ofSeconds(cooldownSeconds));
        if (!Boolean.TRUE.equals(acquiredCooldown)) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_CODE_COOLDOWN);
        }

        String code = generateSixDigitCode();
        String codeHash = hashCode(purpose, normalizedEmail, code);

        try {
            redis.opsForHash().putAll(codeKey, Map.of(
                    HASH_FIELD_CODE_HASH, codeHash,
                    HASH_FIELD_ATTEMPTS, "0"));
            redis.expire(codeKey, Duration.ofSeconds(ttlSeconds));

            MailMessage mailMessage = buildVerificationMail(purpose, normalizedEmail, code, ttlSeconds);
            mailSenderExecutor.send(mailMessage);
        } catch (RuntimeException e) {
            // 发信失败时清理验证码与冷却键，允许用户立即重试
            safeDelete(redis, codeKey);
            safeDelete(redis, cooldownKey);
            throw e;
        }

        incrementDailyCounter(redis, dailyEmailKey);
        incrementDailyCounter(redis, dailyIpKey);
        return new EmailCodeSendVO(cooldownSeconds, ttlSeconds);
    }

    @Override
    public void verifyAndConsume(MailPurposeEnum purpose, String normalizedEmail, String rawCode) {
        if (purpose == null || normalizedEmail == null || normalizedEmail.isBlank()) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_CODE_INVALID);
        }
        if (rawCode == null) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_CODE_INVALID);
        }
        String trimmedCode = rawCode.trim();
        if (!SIX_DIGIT_PATTERN.matcher(trimmedCode).matches()) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_CODE_INVALID);
        }

        StringRedisTemplate redis = requireRedis();
        int maxAttempts = Math.max(1, properties.getMail().getMaxVerifyAttempts());
        String codeKey = RedisKeyConstant.buildEmailCodeKey(purpose.name(), normalizedEmail);
        String expectedHash = hashCode(purpose, normalizedEmail, trimmedCode);

        Long result = redis.execute(
                VERIFY_AND_CONSUME_SCRIPT,
                List.of(codeKey),
                expectedHash,
                String.valueOf(maxAttempts));
        if (result == null || result == -1L) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_CODE_INVALID, "验证码错误或已过期");
        }
        if (result == -2L) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_CODE_TOO_MANY_ATTEMPTS);
        }
        if (result != 1L) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_CODE_INVALID, "验证码错误");
        }
    }

    static String hashCode(MailPurposeEnum purpose, String normalizedEmail, String code) {
        String raw = purpose.name() + ":" + normalizedEmail + ":" + code;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }

    private static String generateSixDigitCode() {
        int value = SECURE_RANDOM.nextInt(1_000_000);
        return String.format("%06d", value);
    }

    private MailMessage buildVerificationMail(
            MailPurposeEnum purpose,
            String to,
            String code,
            int ttlSeconds) {
        String brand = properties.getMail().getFromName();
        if (brand == null || brand.isBlank()) {
            brand = "Epsilon";
        }
        int minutes = Math.max(1, ttlSeconds / 60);
        String scene = purpose.getDisplayName();
        String subject = "[" + brand + "] " + scene + "验证码：" + code;
        String text = String.format(
                "您正在进行%s操作，本次验证码为：%s，有效期 %d 分钟。如非本人操作请忽略此邮件。",
                scene, code, minutes);
        String html = "<div style=\"font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;"
                + "max-width:520px;margin:0 auto;padding:24px;color:#1f2937;\">"
                + "<h2 style=\"margin:0 0 12px;font-size:20px;\">" + brand + " · " + scene + "</h2>"
                + "<p style=\"margin:0 0 16px;font-size:14px;line-height:1.6;\">您的邮箱验证码为：</p>"
                + "<div style=\"font-size:32px;font-weight:700;letter-spacing:8px;padding:16px 24px;"
                + "background:#f3f4f6;border-radius:10px;text-align:center;color:#111827;\">" + code + "</div>"
                + "<p style=\"margin:16px 0 0;font-size:13px;color:#6b7280;\">验证码 " + minutes
                + " 分钟内有效，请勿向他人泄露。如非本人操作请忽略本邮件。</p>"
                + "</div>";
        return new MailMessage(to, subject, text, html, purpose, code);
    }

    private StringRedisTemplate requireRedis() {
        StringRedisTemplate template = redisTemplateProvider != null
                ? redisTemplateProvider.getIfAvailable()
                : null;
        if (template == null) {
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "Redis 服务暂不可用");
        }
        return template;
    }

    private static long readLongCounter(StringRedisTemplate redis, String key) {
        String val = redis.opsForValue().get(key);
        if (val == null || val.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(val.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static void incrementDailyCounter(StringRedisTemplate redis, String key) {
        Long count = redis.opsForValue().increment(key);
        if (count != null && count == 1L) {
            redis.expire(key, DAILY_COUNTER_TTL);
        }
    }

    private static void safeDelete(StringRedisTemplate redis, String key) {
        try {
            redis.delete(key);
        } catch (Exception e) {
            logger.warn("清理 Redis 验证码键失败，key={}, error={}", key, e.getMessage());
        }
    }
}
