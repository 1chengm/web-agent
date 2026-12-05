package com.mcc.webagent.channel.router;

import com.mcc.webagent.common.enums.ChannelCommandActionEnum;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * IM 渠道纯确定性指令路由器（Fast Path，0ms 零额外 LLM 调用）：
 * <ol>
 *   <li>显式斜杠指令与极简精确别名：{@code /bind}、{@code /help}（{@code 帮助}）、{@code /new}（{@code 新对话}）、
 *       {@code /tasks}（{@code 任务列表}）、{@code /ppt}、{@code /web}、{@code /web publish} / {@code /publish}；</li>
 *   <li>当窗口存在唯一近期 {@code OUTLINE_DRAFT} PPT 任务时，仅匹配精确短确认词（如「确认」「开始生成」「生成」「ok」）
 *       返回 {@link ChannelCommandActionEnum#CONTINUE_PPT_OUTLINE}，其余模糊中文统一交由 {@link ChannelIntentRouter} 裁决；</li>
 *   <li>集中收口所有 {@code #seq} 任务编号解析与剥离正则，避免跨类重复定义。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Component
public class ChannelCommandRouter {

    private static final Set<String> HELP_ALIASES = Set.of("帮助");
    private static final Set<String> NEW_CHAT_ALIASES = Set.of("新对话", "开启新话题");
    private static final Set<String> TASK_LIST_ALIASES = Set.of("任务列表", "近期任务", "查看任务");

    private static final Set<String> OUTLINE_CONFIRM_TOKENS = Set.of(
            "确认", "确认生成", "开始生成", "直接生成", "继续生成", "生成", "生成吧",
            "可以", "好的", "好", "没问题", "ok", "yes", "confirm", "go");

    private static final Pattern EXPLICIT_TASK_SEQ_PATTERN =
            Pattern.compile("(?<![a-zA-Z0-9_/])[#＃]([1-9]\\d{0,4})(?![0-9a-fA-F])");
    private static final Pattern LEADING_TASK_SEQ_PATTERN =
            Pattern.compile("^\\s*[#＃]([1-9]\\d{0,4})(?![0-9a-fA-F])(?:\\s+|$)");

    /**
     * 执行无大纲待确认态的纯指令确定性路由（用于前置 {@code /bind} / {@code /help} 识别）。
     */
    public ChannelCommandDecision route(String rawText) {
        return route(rawText, false);
    }

    /**
     * 基于入站文本与当前窗口是否存在唯一近期 {@code OUTLINE_DRAFT} 任务执行确定性指令路由。
     *
     * @param rawText               入站纯文本
     * @param hasUniqueOutlineDraft 窗口是否存在唯一近期未归档的 PPT 大纲草稿
     * @return 路由决策载体
     */
    public ChannelCommandDecision route(String rawText, boolean hasUniqueOutlineDraft) {
        String trimmed = rawText != null ? rawText.trim() : "";
        if (trimmed.isEmpty()) {
            return new ChannelCommandDecision(ChannelCommandActionEnum.HELP, "", "");
        }

        String bindArg = extractSlashCommandArgument(trimmed, "/bind");
        if (bindArg != null) {
            return new ChannelCommandDecision(ChannelCommandActionEnum.BIND, bindArg, trimmed);
        }

        String helpArg = extractSlashCommandArgument(trimmed, "/help");
        if (helpArg != null || HELP_ALIASES.contains(trimmed)) {
            return new ChannelCommandDecision(ChannelCommandActionEnum.HELP, "", trimmed);
        }

        String newArg = extractSlashCommandArgument(trimmed, "/new");
        if (newArg != null || NEW_CHAT_ALIASES.contains(trimmed)) {
            return new ChannelCommandDecision(ChannelCommandActionEnum.NEW_CHAT, "", trimmed);
        }

        String tasksArg = extractSlashCommandArgument(trimmed, "/tasks");
        if (tasksArg != null || TASK_LIST_ALIASES.contains(trimmed)) {
            return new ChannelCommandDecision(ChannelCommandActionEnum.LIST_TASKS, "", trimmed);
        }

        String pptArg = extractSlashCommandArgument(trimmed, "/ppt");
        if (pptArg != null) {
            return new ChannelCommandDecision(ChannelCommandActionEnum.START_PPT, pptArg, trimmed);
        }

        String webArg = extractSlashCommandArgument(trimmed, "/web");
        if (webArg != null) {
            String publishVersionArg = extractSubcommandArgument(webArg, "publish");
            if (publishVersionArg != null) {
                return new ChannelCommandDecision(ChannelCommandActionEnum.PUBLISH_WEB_APP, publishVersionArg, trimmed);
            }
            return new ChannelCommandDecision(ChannelCommandActionEnum.START_WEB_APP, webArg, trimmed);
        }

        String publishArg = extractSlashCommandArgument(trimmed, "/publish");
        if (publishArg != null) {
            return new ChannelCommandDecision(ChannelCommandActionEnum.PUBLISH_WEB_APP, publishArg, trimmed);
        }

        if (hasUniqueOutlineDraft && isExactOutlineConfirmation(trimmed)) {
            return new ChannelCommandDecision(ChannelCommandActionEnum.CONTINUE_PPT_OUTLINE, trimmed, trimmed);
        }

        return new ChannelCommandDecision(ChannelCommandActionEnum.CONTINUE_CURRENT, trimmed, trimmed);
    }

    /**
     * 解析文本中任意位置显式指明的任务编号（如 {@code #2}、{@code #2 换成深蓝科技}、{@code /web publish #2 v1}）；
     * 不匹配或非正整数时返回 {@code null}。
     */
    public static Integer parseExplicitTaskSeq(String rawText) {
        return parseFirstGroupPositiveInt(rawText, EXPLICIT_TASK_SEQ_PATTERN);
    }

    /**
     * 解析文本行首显式指明的任务编号（如 {@code #2 换成深蓝科技} 或裸 {@code #2}）；不匹配返回 {@code null}。
     */
    public static Integer parseLeadingExplicitTaskSeq(String rawText) {
        return parseFirstGroupPositiveInt(rawText, LEADING_TASK_SEQ_PATTERN);
    }

    /**
     * 剥离文本行首的 {@code #seq} 前缀并返回剩余需求正文。
     */
    public static String stripLeadingTaskSeq(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return "";
        }
        return LEADING_TASK_SEQ_PATTERN.matcher(rawText).replaceFirst("").trim();
    }

    /**
     * 剥离参数中所有 {@code #seq} 标记（如将 {@code #2 v1} 清理为 {@code v1}）。
     */
    public static String stripTaskSeqTokens(String rawArg) {
        if (rawArg == null || rawArg.isBlank()) {
            return "";
        }
        return EXPLICIT_TASK_SEQ_PATTERN.matcher(rawArg).replaceAll("").trim();
    }

    /**
     * 解析 {@code /web publish} 后附带的可选版本号参数（如 {@code v2} / {@code V2} / {@code 2}）。
     */
    public static Integer parsePublishVersion(String rawArg) {
        if (rawArg == null || rawArg.isBlank()) {
            return null;
        }
        String cleaned = rawArg.trim();
        if (cleaned.startsWith("v") || cleaned.startsWith("V")) {
            cleaned = cleaned.substring(1).trim();
        }
        if (cleaned.isEmpty()) {
            return null;
        }
        try {
            int version = Integer.parseInt(cleaned);
            return version > 0 ? version : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 判断文本是否包含显式网页发布语义关键词。
     */
    public static boolean looksLikePublishRequest(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("发布") || lower.contains("上线") || lower.contains("publish");
    }

    private static Integer parseFirstGroupPositiveInt(String rawText, Pattern pattern) {
        if (rawText == null || rawText.isBlank()) {
            return null;
        }
        Matcher matcher = pattern.matcher(rawText);
        if (!matcher.find()) {
            return null;
        }
        try {
            int seq = Integer.parseInt(matcher.group(1));
            return seq > 0 ? seq : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String extractSlashCommandArgument(String trimmed, String slashCommand) {
        int cmdLen = slashCommand.length();
        if (trimmed.length() < cmdLen) {
            return null;
        }
        if (!trimmed.regionMatches(true, 0, slashCommand, 0, cmdLen)) {
            return null;
        }
        if (trimmed.length() == cmdLen) {
            return "";
        }
        char boundary = trimmed.charAt(cmdLen);
        if (!Character.isWhitespace(boundary)) {
            return null;
        }
        return trimmed.substring(cmdLen).trim();
    }

    private static String extractSubcommandArgument(String arg, String subcommand) {
        if (arg == null || arg.isEmpty()) {
            return null;
        }
        return extractSlashCommandArgument(arg.trim(), subcommand);
    }

    private static boolean isExactOutlineConfirmation(String trimmed) {
        int end = trimmed.length();
        while (end > 0 && isTrailingPunctuation(trimmed.charAt(end - 1))) {
            end--;
        }
        if (end <= 0) {
            return false;
        }
        String normalized = trimmed.substring(0, end).trim().toLowerCase(Locale.ROOT);
        return OUTLINE_CONFIRM_TOKENS.contains(normalized);
    }

    private static boolean isTrailingPunctuation(char ch) {
        return ch == '。' || ch == '！' || ch == '!' || ch == '.' || ch == '~' || ch == '～';
    }
}
