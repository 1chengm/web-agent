package com.mcc.webagent.common.constant;

/**
 * 会话与轮次业务常量类。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public final class ChatConstant {

    /**
     * 会话 sessionId 前缀（格式：chat-{id}）。
     */
    public static final String SESSION_ID_PREFIX = "chat-";

    /**
     * 数据库自增主键生成前的临时 sessionId 前缀。
     */
    public static final String TEMP_SESSION_ID_PREFIX = "tmp-";

    /**
     * 用户未指定标题时的默认会话标题。
     */
    public static final String DEFAULT_CONVERSATION_TITLE = "新对话";

    /**
     * 派生会话的默认兜底标题。
     */
    public static final String DEFAULT_FORK_TITLE = "派生会话";

    /**
     * 会话标题最大长度。
     */
    public static final int MAX_TITLE_LENGTH = 200;

    /**
     * 基于首条用户消息自动生成标题的最大截断长度。
     */
    public static final int AUTO_TITLE_SNIPPET_LENGTH = 40;

    /**
     * 消息摘要字段 {@code chat_message.text_preview} 最大长度。
     */
    public static final int MAX_TEXT_PREVIEW_LENGTH = 300;

    /**
     * 会话列表默认分页大小。
     */
    public static final int DEFAULT_PAGE_SIZE = 20;

    /**
     * 会话列表最大分页大小。
     */
    public static final int MAX_PAGE_SIZE = 100;

    /**
     * 历史消息默认分页条数。
     */
    public static final int DEFAULT_MESSAGE_LIMIT = 50;

    /**
     * 历史消息最大分页条数。
     */
    public static final int MAX_MESSAGE_LIMIT = 100;

    /**
     * 单轮用户输入内容默认最大长度。
     */
    public static final int DEFAULT_MAX_CONTENT_LENGTH = 100_000;

    /**
     * 单轮次 Redis Stream 默认最大保留条数。
     */
    public static final long DEFAULT_STREAM_MAX_LEN = 20_000L;

    /**
     * 单轮次 Redis Stream 默认过期时间（秒）。
     */
    public static final long DEFAULT_STREAM_TTL_SECONDS = 3600L;

    /**
     * SSE 心跳最小发送间隔（秒）。
     */
    public static final long MIN_HEARTBEAT_INTERVAL_SECONDS = 5L;

    /**
     * 连续思考/正文增量帧默认微批合并窗口（毫秒）。
     */
    public static final long DEFAULT_DELTA_COALESCE_MS = 40L;

    /**
     * 单次微批合并缓冲最大字符数，达到后立即刷盘推送。
     */
    public static final int MAX_DELTA_COALESCE_CHARS = 1024;

    /**
     * JWT 默认有效期（秒，7 天）。
     */
    public static final long DEFAULT_JWT_TTL_SECONDS = 604800L;

    /**
     * 邮箱最大长度。
     */
    public static final int MAX_EMAIL_LENGTH = 255;

    /**
     * 用户昵称最大长度。
     */
    public static final int MAX_NICKNAME_LENGTH = 64;

    /**
     * 密码最小长度。
     */
    public static final int MIN_PASSWORD_LENGTH = 6;

    /**
     * 密码最大长度。
     */
    public static final int MAX_PASSWORD_LENGTH = 128;

    /**
     * 用户头像 URL 最大长度。
     */
    public static final int MAX_AVATAR_URL_LENGTH = 512;

    /**
     * 逻辑删除状态：未删除。
     */
    public static final short DELETE_FLAG_ACTIVE = 0;

    /**
     * 逻辑删除状态：已删除。
     */
    public static final short DELETE_FLAG_DELETED = 1;

    private ChatConstant() {
    }
}
