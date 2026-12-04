package com.mcc.webagent.common.util;

import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.model.dto.OAuthUserProfileDTO;
import org.springframework.util.StringUtils;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 用户账号无状态参数校验与展示值规整工具类。
 *
 * @author web-agent
 * @since 2026-12-04
 */
public final class UserValidationUtils {

    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}$");

    private UserValidationUtils() {
    }

    /**
     * 标准化（trim + lowercase）并校验邮箱格式与长度。
     */
    public static String normalizeAndValidateEmail(String rawEmail) {
        if (!StringUtils.hasText(rawEmail)) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_EMAIL);
        }
        String normalized = rawEmail.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() > ChatConstant.MAX_EMAIL_LENGTH
                || !EMAIL_PATTERN.matcher(normalized).matches()) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_EMAIL);
        }
        return normalized;
    }

    /**
     * 校验密码长度（6-128 字符，不可全为空白）。
     */
    public static void validatePassword(String rawPassword) {
        if (!StringUtils.hasText(rawPassword)
                || rawPassword.length() < ChatConstant.MIN_PASSWORD_LENGTH
                || rawPassword.length() > ChatConstant.MAX_PASSWORD_LENGTH) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PASSWORD);
        }
    }

    /**
     * 邮箱注册时解析展示昵称：填写则校验 1-64 字符；未填则取邮箱 {@code @} 前缀并截断至 64 字符。
     */
    public static String resolveEmailRegisterNickname(String rawNickname, String normalizedEmail) {
        if (StringUtils.hasText(rawNickname)) {
            String trimmed = rawNickname.trim();
            if (trimmed.length() > ChatConstant.MAX_NICKNAME_LENGTH) {
                throw BusinessException.of(ErrorCodeEnum.INVALID_NICKNAME);
            }
            return trimmed;
        }
        int atIndex = normalizedEmail != null ? normalizedEmail.indexOf('@') : -1;
        String prefix = atIndex > 0 ? normalizedEmail.substring(0, atIndex) : "User";
        return truncateNickname(prefix);
    }

    /**
     * 第三方 OAuth 静默注册昵称优先级：{@code providerNickname} -> {@code providerUsername} -> {@code "GitHub_" + id}（截断至 64 字符）。
     */
    public static String resolveOAuthNickname(OAuthUserProfileDTO profile) {
        if (profile == null) {
            return "User";
        }
        if (StringUtils.hasText(profile.getProviderNickname())) {
            return truncateNickname(profile.getProviderNickname());
        }
        if (StringUtils.hasText(profile.getProviderUsername())) {
            return truncateNickname(profile.getProviderUsername());
        }
        String prefix = StringUtils.hasText(profile.getProvider()) ? profile.getProvider() : "OAuth";
        if ("GITHUB".equalsIgnoreCase(prefix)) {
            prefix = "GitHub";
        } else if ("QQ".equalsIgnoreCase(prefix)) {
            prefix = "QQ";
        }
        String suffix = profile.getProviderUserId() != null ? profile.getProviderUserId() : "user";
        if ("QQ".equals(prefix) && suffix.length() > 8) {
            suffix = suffix.substring(0, 8);
        }
        return truncateNickname(prefix + "_" + suffix);
    }

    public static String truncateNickname(String value) {
        if (!StringUtils.hasText(value)) {
            return "User";
        }
        String trimmed = value.trim();
        return trimmed.length() > ChatConstant.MAX_NICKNAME_LENGTH
                ? trimmed.substring(0, ChatConstant.MAX_NICKNAME_LENGTH)
                : trimmed;
    }

    public static String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }
}
