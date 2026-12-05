package com.mcc.webagent.common.constant;

/**
 * Redis 键前缀及键名构造常量类。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public final class RedisKeyConstant {

    /**
     * 轮次 SSE 事件流键前缀，完整格式：turn:events:{turnId}。
     */
    public static final String TURN_EVENTS_PREFIX = "turn:events:";

    /**
     * 用户沙箱互斥锁键前缀，完整格式：sandbox:lock:user:{userId}。
     */
    public static final String USER_SANDBOX_LOCK_PREFIX = "sandbox:lock:user:";

    /**
     * 邮箱验证码键前缀，完整格式：auth:email:code:{purpose}:{email}。
     */
    public static final String AUTH_EMAIL_CODE_PREFIX = "auth:email:code:";

    /**
     * 邮箱验证码发送冷却键前缀，完整格式：auth:email:cooldown:{purpose}:{email}。
     */
    public static final String AUTH_EMAIL_COOLDOWN_PREFIX = "auth:email:cooldown:";

    /**
     * 邮箱验证码按日按邮箱频控键前缀，完整格式：auth:email:daily:email:{yyyyMMdd}:{email}。
     */
    public static final String AUTH_EMAIL_DAILY_EMAIL_PREFIX = "auth:email:daily:email:";

    /**
     * 邮箱验证码按日按 IP 频控键前缀，完整格式：auth:email:daily:ip:{yyyyMMdd}:{ip}。
     */
    public static final String AUTH_EMAIL_DAILY_IP_PREFIX = "auth:email:daily:ip:";

    /**
     * OAuth 一次性 state 键前缀，完整格式：oauth:state:{state}。
     */
    public static final String OAUTH_STATE_PREFIX = "oauth:state:";

    /**
     * IM 渠道反向绑定码键前缀，完整格式：channel:bind:code:{code}。
     */
    public static final String CHANNEL_BIND_CODE_PREFIX = "channel:bind:code:";

    /**
     * IM 群聊每小时频控 Hash 键前缀，完整格式：channel:group:limit:{yyyyMMddHH}:{channel}:{groupId}
     * （field 为 {@code chat} / {@code ppt} / {@code web}）。
     */
    public static final String CHANNEL_GROUP_LIMIT_PREFIX = "channel:group:limit:";

    private RedisKeyConstant() {
    }

    /**
     * 构造轮次 SSE 事件流 Redis Stream 键。
     *
     * @param turnId 轮次主键 ID
     * @return Redis 键名
     */
    public static String buildTurnStreamKey(Long turnId) {
        return TURN_EVENTS_PREFIX + turnId;
    }

    /**
     * 构造用户级沙箱分布式锁 Redis 键。
     *
     * @param userId 用户主键 ID
     * @return Redis 键名
     */
    public static String buildUserSandboxLockKey(Long userId) {
        return USER_SANDBOX_LOCK_PREFIX + userId;
    }

    /**
     * 构造邮箱验证码 Redis Hash 键。
     */
    public static String buildEmailCodeKey(String purpose, String normalizedEmail) {
        return AUTH_EMAIL_CODE_PREFIX + purpose + ":" + normalizedEmail;
    }

    /**
     * 构造邮箱验证码冷却期 Redis 键。
     */
    public static String buildEmailCooldownKey(String purpose, String normalizedEmail) {
        return AUTH_EMAIL_COOLDOWN_PREFIX + purpose + ":" + normalizedEmail;
    }

    /**
     * 构造邮箱按日发信限额 Redis 键。
     */
    public static String buildEmailDailyKey(String yyyyMMdd, String normalizedEmail) {
        return AUTH_EMAIL_DAILY_EMAIL_PREFIX + yyyyMMdd + ":" + normalizedEmail;
    }

    /**
     * 构造客户端 IP 按日发信限额 Redis 键。
     */
    public static String buildIpDailyKey(String yyyyMMdd, String sanitizedIp) {
        return AUTH_EMAIL_DAILY_IP_PREFIX + yyyyMMdd + ":" + sanitizedIp;
    }

    /**
     * 构造 OAuth 一次性授权 state Redis 键。
     */
    public static String buildOAuthStateKey(String state) {
        return OAUTH_STATE_PREFIX + state;
    }

    /**
     * 构造 IM 渠道反向绑定码 Redis 键。
     */
    public static String buildChannelBindCodeKey(String code) {
        return CHANNEL_BIND_CODE_PREFIX + code;
    }

    /**
     * 构造 IM 群聊每小时频控 Redis Hash 键（field 为 {@code chat} / {@code ppt} / {@code web}）。
     */
    public static String buildChannelGroupLimitKey(String yyyyMMddHH, String channelType, String externalGroupId) {
        return CHANNEL_GROUP_LIMIT_PREFIX + yyyyMMddHH + ":" + channelType + ":" + externalGroupId;
    }
}
