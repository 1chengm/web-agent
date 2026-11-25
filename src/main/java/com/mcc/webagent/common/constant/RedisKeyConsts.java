package com.mcc.webagent.common.constant;

/**
 * Redis 键前缀及键名构造常量类。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public final class RedisKeyConsts {

    /**
     * 用户认证会话键前缀，完整格式：auth:session:{jti}。
     */
    public static final String AUTH_SESSION_PREFIX = "auth:session:";

    /**
     * 轮次 SSE 事件流键前缀，完整格式：turn:events:{turnId}。
     */
    public static final String TURN_EVENTS_PREFIX = "turn:events:";

    /**
     * 用户沙箱互斥锁键前缀，完整格式：sandbox:lock:user:{userId}。
     */
    public static final String USER_SANDBOX_LOCK_PREFIX = "sandbox:lock:user:";

    private RedisKeyConsts() {
    }

    /**
     * 构造用户认证会话 Redis 键。
     *
     * @param jti JWT 唯一标识
     * @return Redis 键名
     */
    public static String buildAuthSessionKey(String jti) {
        return AUTH_SESSION_PREFIX + jti;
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
}
