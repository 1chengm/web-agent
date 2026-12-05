package com.mcc.webagent.channel.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * IM 群聊 3 级降级发言人标签（{@code speakerLabel}）解析与防提示词注入清洗工具类：
 * <ol>
 *   <li>Tier 1：已绑定 Epsilon 账号的 {@code users.nickname}；</li>
 *   <li>Tier 2：IM 平台事件体携带的昵称（如 QQ {@code member_nickname} / {@code username}）；</li>
 *   <li>Tier 3：基于 {@code SHA-256(channel + ":" + groupId + ":" + externalUserId)} 前 4 位小写 hex 的稳定短匿名代号（{@code 群友#a3f9}）。</li>
 * </ol>
 * 所有昵称均会清洗 {@code \r \n \t [ ] < >} 并截断至 20 字符以内，彻底防改名注入。
 *
 * @author web-agent
 * @since 2026-12-05
 */
public final class GroupSpeakerLabelUtils {

    private static final int MAX_LABEL_LENGTH = 20;
    private static final String ANONYMOUS_PREFIX = "群友#";
    private static final int ANONYMOUS_HASH_HEX_LEN = 4;
    private static final String PROMPT_PREFIX_START = "[发言人: ";
    private static final String PROMPT_PREFIX_END = "] ";
    private static final Pattern FORBIDDEN_CHARS_PATTERN = Pattern.compile("[\\r\\n\\t\\[\\]<>]");
    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern LEADING_SPEAKER_PREFIX_PATTERN = Pattern.compile("^\\[发言人:\\s*[^\\]]*]\\s*");

    private GroupSpeakerLabelUtils() {
    }

    /**
     * 按 3 级降级策略解析群聊发送者的安全显示标签。
     *
     * @param boundUserNickname 已绑定 Epsilon 用户的昵称（可空）
     * @param externalNickname  IM 事件体携带的外部昵称（可空）
     * @param channelType       渠道编码（如 {@code feishu} / {@code qq_bot}）
     * @param externalGroupId   群 ID
     * @param externalUserId    外部发送者 ID
     * @return 非空且已防注入清洗的发言人标签
     */
    public static String resolve(
            String boundUserNickname,
            String externalNickname,
            String channelType,
            String externalGroupId,
            String externalUserId) {
        String tier1 = sanitize(boundUserNickname);
        if (!tier1.isEmpty()) {
            return tier1;
        }
        String tier2 = sanitize(externalNickname);
        if (!tier2.isEmpty()) {
            return tier2;
        }
        return buildAnonymousLabel(channelType, externalGroupId, externalUserId);
    }

    /**
     * 移除换行/制表符及 {@code [ ] < >} 等注入符号，折叠多余空白并截断至 20 字符以内。
     */
    public static String sanitize(String raw) {
        if (raw == null) {
            return "";
        }
        String stripped = FORBIDDEN_CHARS_PATTERN.matcher(raw).replaceAll("");
        String collapsed = MULTI_SPACE_PATTERN.matcher(stripped).replaceAll(" ").trim();
        if (collapsed.length() > MAX_LABEL_LENGTH) {
            return collapsed.substring(0, MAX_LABEL_LENGTH).trim();
        }
        return collapsed;
    }

    /**
     * 构造注入模型输入的群聊发言人前缀（不污染原始落库文本与自动标题）。
     */
    public static String buildPromptPrefix(String speakerLabel) {
        String safe = sanitize(speakerLabel);
        if (safe.isEmpty()) {
            return "";
        }
        return PROMPT_PREFIX_START + safe + PROMPT_PREFIX_END;
    }

    /**
     * 剥离文本开头可能残留的 {@code [发言人: xxx] } 前缀（供自动会话标题兜底防御）。
     */
    public static String stripLeadingSpeakerPrefix(String content) {
        if (content == null) {
            return "";
        }
        return LEADING_SPEAKER_PREFIX_PATTERN.matcher(content.trim()).replaceFirst("").trim();
    }

    private static String buildAnonymousLabel(String channelType, String externalGroupId, String externalUserId) {
        String seed = safePart(channelType) + ":" + safePart(externalGroupId) + ":" + safePart(externalUserId);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(seed.getBytes(StandardCharsets.UTF_8));
            String hex = HexFormat.of().formatHex(digest);
            return ANONYMOUS_PREFIX + hex.substring(0, ANONYMOUS_HASH_HEX_LEN);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256 算法", e);
        }
    }

    private static String safePart(String raw) {
        return raw != null ? raw.trim() : "";
    }
}
