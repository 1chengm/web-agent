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
     * IM 渠道绑定码试错频控键前缀，完整格式：channel:bind:fail:{channel}:{externalUserId}。
     */
    public static final String CHANNEL_BIND_FAIL_PREFIX = "channel:bind:fail:";

    /**
     * IM 渠道入站事件幂等去重键前缀，完整格式：channel:dedup:{channel}:{eventId}。
     */
    public static final String CHANNEL_EVENT_DEDUP_PREFIX = "channel:dedup:";

    /**
     * IM 聊天窗口短粒度串行锁键前缀，完整格式：channel:chat:lock:{channel}:{appId}:{scope}:{chatId}。
     */
    public static final String CHANNEL_CHAT_LOCK_PREFIX = "channel:chat:lock:";

    /**
     * IM 渠道 AccessToken 缓存键前缀，完整格式：channel:token:{channel}:{appId}。
     */
    public static final String CHANNEL_ACCESS_TOKEN_PREFIX = "channel:token:";

    /**
     * QQ 机器人同 msg_id 被动回复递增序号键前缀，完整格式：channel:qq:msgseq:{msgId}。
     */
    public static final String CHANNEL_QQ_MSGSEQ_PREFIX = "channel:qq:msgseq:";

    /**
     * IM 群聊每小时聊天频控键前缀，完整格式：channel:group:chat:{yyyyMMddHH}:{channel}:{groupId}。
     */
    public static final String CHANNEL_GROUP_CHAT_LIMIT_PREFIX = "channel:group:chat:";

    /**
     * IM 群聊每小时 PPT 频控键前缀，完整格式：channel:group:ppt:{yyyyMMddHH}:{channel}:{groupId}。
     */
    public static final String CHANNEL_GROUP_PPT_LIMIT_PREFIX = "channel:group:ppt:";

    /**
     * IM 群聊每小时 Web 应用构建频控键前缀，完整格式：channel:group:web:{yyyyMMddHH}:{channel}:{groupId}。
     */
    public static final String CHANNEL_GROUP_WEB_LIMIT_PREFIX = "channel:group:web:";

    /**
     * IM 渠道多任务歧义反问（CLARIFY）120s 暂存键前缀，完整格式：channel:clarify:{channel}:{appId}:{scope}:{chatId}:{extUserId}。
     */
    public static final String CHANNEL_CLARIFY_PREFIX = "channel:clarify:";

    /**
     * IM 常驻主干会话忙时暂存里程碑摘要队列键前缀，完整格式：channel:trunk:pending:{trunkConversationId}。
     */
    public static final String CHANNEL_TRUNK_PENDING_NOTES_PREFIX = "channel:trunk:pending:";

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
     * 构造 IM 渠道绑定码试错频控 Redis 键。
     */
    public static String buildChannelBindFailKey(String channelType, String externalUserId) {
        return CHANNEL_BIND_FAIL_PREFIX + channelType + ":" + externalUserId;
    }

    /**
     * 构造 IM 渠道入站事件去重 Redis 键。
     */
    public static String buildChannelEventDedupKey(String channelType, String eventId) {
        return CHANNEL_EVENT_DEDUP_PREFIX + channelType + ":" + eventId;
    }

    /**
     * 构造 IM 聊天窗口串行锁 Redis 键。
     */
    public static String buildChannelChatLockKey(
            String channelType,
            String appId,
            String chatScope,
            String externalChatId) {
        String safeAppId = appId != null ? appId : "";
        return CHANNEL_CHAT_LOCK_PREFIX + channelType + ":" + safeAppId + ":" + chatScope + ":" + externalChatId;
    }

    /**
     * 构造 IM 渠道 AccessToken 缓存 Redis 键。
     */
    public static String buildChannelAccessTokenKey(String channelType, String appId) {
        return CHANNEL_ACCESS_TOKEN_PREFIX + channelType + ":" + appId;
    }

    /**
     * 构造 QQ 机器人被动回复 msg_seq 递增 Redis 键。
     */
    public static String buildQqMsgSeqKey(String msgId) {
        return CHANNEL_QQ_MSGSEQ_PREFIX + msgId;
    }

    /**
     * 构造 IM 群聊每小时聊天频控 Redis 键。
     */
    public static String buildChannelGroupChatLimitKey(String yyyyMMddHH, String channelType, String externalGroupId) {
        return CHANNEL_GROUP_CHAT_LIMIT_PREFIX + yyyyMMddHH + ":" + channelType + ":" + externalGroupId;
    }

    /**
     * 构造 IM 群聊每小时 PPT 频控 Redis 键。
     */
    public static String buildChannelGroupPptLimitKey(String yyyyMMddHH, String channelType, String externalGroupId) {
        return CHANNEL_GROUP_PPT_LIMIT_PREFIX + yyyyMMddHH + ":" + channelType + ":" + externalGroupId;
    }

    /**
     * 构造 IM 群聊每小时 Web 应用构建频控 Redis 键。
     */
    public static String buildChannelGroupWebLimitKey(String yyyyMMddHH, String channelType, String externalGroupId) {
        return CHANNEL_GROUP_WEB_LIMIT_PREFIX + yyyyMMddHH + ":" + channelType + ":" + externalGroupId;
    }

    /**
     * 构造 IM 多任务歧义澄清（CLARIFY）状态 Redis 键。
     */
    public static String buildChannelClarifyKey(
            String channelType,
            String appId,
            String chatScope,
            String externalChatId,
            String externalUserId) {
        String safeAppId = appId != null ? appId : "";
        return CHANNEL_CLARIFY_PREFIX + channelType + ":" + safeAppId + ":" + chatScope + ":"
                + externalChatId + ":" + externalUserId;
    }

    /**
     * 构造常驻主干会话里程碑待回流摘要暂存 Redis 键。
     */
    public static String buildChannelTrunkPendingNotesKey(Long trunkConversationId) {
        return CHANNEL_TRUNK_PENDING_NOTES_PREFIX + trunkConversationId;
    }
}
