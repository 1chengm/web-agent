package com.mcc.webagent.channel.router;

import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelCommandActionEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.PptStageEnum;
import com.mcc.webagent.model.dto.ConversationDTO;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * IM 渠道纯确定性指令路由器（Fast Path，0ms 零额外 LLM 调用）：
 * <ol>
 *   <li>显式斜杠与中文快捷指令：{@code /bind}、{@code /help}（{@code 帮助}）、{@code /new}（{@code 新对话}/{@code 开启新话题}）、
 *       {@code /tasks}（{@code 任务列表}/{@code 近期任务}/{@code 查看任务}）、{@code /ppt}、{@code /web}、{@code /web publish}；</li>
 *   <li>当活跃会话为 {@code PPT} 且处于 {@code OUTLINE / OUTLINE_DRAFT} 时，先执行新主题防误截守卫（命中新任务触发词放行给 Slow Path Router），
 *       否则匹配确认词或改大纲词返回 {@link ChannelCommandActionEnum#CONTINUE_PPT_OUTLINE}；</li>
 *   <li>其余统一返回 {@link ChannelCommandActionEnum#CONTINUE_CURRENT}。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Component
public class ChannelCommandRouter {

    private static final List<String> HELP_ALIASES = List.of("帮助", "使用帮助", "指令帮助");
    private static final List<String> NEW_CHAT_ALIASES = List.of("新对话", "开启新话题", "重新开始", "重置对话");
    private static final List<String> TASK_LIST_ALIASES = List.of("任务列表", "近期任务", "查看任务");

    private static final List<String> NEW_TASK_GUARD_KEYWORDS = List.of(
            "再做", "再帮我做", "新建一个", "新做一个", "新做一份", "另外做",
            "重新做一个", "重新做一份", "做个网页", "做个网站", "做一个网页", "做一个网站",
            "建个网站", "建一个网站");

    private static final List<String> OUTLINE_CONFIRM_KEYWORDS = List.of(
            "确认", "可以", "好的", "没问题", "开始生成", "直接生成", "生成吧", "按这个", "就这样",
            "同意", "通过", "下一步", "继续生成", "行", "ok", "yes", "go", "confirm");

    private static final List<String> OUTLINE_EDIT_KEYWORDS = List.of(
            "大纲", "第", "页", "修改", "改一下", "改成", "改为", "调整", "删除", "删掉", "去掉",
            "增加", "加一页", "新增", "补充", "替换", "换个", "主题", "风格", "重做", "重写",
            "合并", "拆分", "顺序", "标题", "要点");

    private static final Pattern EXPLICIT_TASK_SEQ_PATTERN =
            Pattern.compile("(?<![a-zA-Z0-9_/])[#＃]([1-9]\\d{0,4})(?![0-9a-fA-F])");

    /**
     * 基于入站文本与当前活跃会话/PPT 阶段状态执行确定性指令路由。
     *
     * @param rawText            入站纯文本
     * @param activeConversation 当前活跃会话 DTO（可空）
     * @param currentPptStage    当前活跃 PPT 阶段编码（如 {@code OUTLINE}，可空）
     * @param currentPptStatus   当前活跃 PPT 状态编码（如 {@code OUTLINE_DRAFT}，可空）
     * @return 路由决策载体
     */
    public ChannelCommandDecision route(
            String rawText,
            ConversationDTO activeConversation,
            String currentPptStage,
            String currentPptStatus) {
        String trimmed = rawText != null ? rawText.trim() : "";
        if (trimmed.isEmpty()) {
            return new ChannelCommandDecision(ChannelCommandActionEnum.HELP, "", "");
        }

        String bindArg = extractSlashCommandArgument(trimmed, "/bind");
        if (bindArg != null) {
            return new ChannelCommandDecision(ChannelCommandActionEnum.BIND, bindArg, trimmed);
        }

        String helpArg = extractSlashCommandArgument(trimmed, "/help");
        if (helpArg != null || matchesAnyExact(trimmed, HELP_ALIASES)) {
            return new ChannelCommandDecision(ChannelCommandActionEnum.HELP, "", trimmed);
        }

        String newArg = extractSlashCommandArgument(trimmed, "/new");
        if (newArg != null || matchesAnyExact(trimmed, NEW_CHAT_ALIASES)) {
            return new ChannelCommandDecision(ChannelCommandActionEnum.NEW_CHAT, "", trimmed);
        }

        String tasksArg = extractSlashCommandArgument(trimmed, "/tasks");
        if (tasksArg != null || matchesAnyExact(trimmed, TASK_LIST_ALIASES)) {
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

        if (isPptOutlineDraftState(activeConversation, currentPptStage, currentPptStatus)
                && matchesPptOutlineContinuation(trimmed)) {
            return new ChannelCommandDecision(ChannelCommandActionEnum.CONTINUE_PPT_OUTLINE, trimmed, trimmed);
        }

        return new ChannelCommandDecision(ChannelCommandActionEnum.CONTINUE_CURRENT, trimmed, trimmed);
    }

    /**
     * 精准匹配斜杠指令前缀（大小写不敏感），要求指令后为字符串结尾或空白字符；不匹配返回 {@code null}。
     */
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

    /**
     * 精准匹配子指令前缀（如 {@code /web} 后的 {@code publish}，大小写不敏感）；不匹配返回 {@code null}。
     */
    private static String extractSubcommandArgument(String arg, String subcommand) {
        if (arg == null || arg.isEmpty()) {
            return null;
        }
        return extractSlashCommandArgument(arg.trim(), subcommand);
    }

    private static boolean matchesAnyExact(String text, List<String> aliases) {
        for (String alias : aliases) {
            if (alias.equalsIgnoreCase(text)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPptOutlineDraftState(
            ConversationDTO activeConversation,
            String currentPptStage,
            String currentPptStatus) {
        if (activeConversation == null || !AgentModeEnum.PPT.matches(activeConversation.getMode())) {
            return false;
        }
        if (PptDeckStatusEnum.OUTLINE_DRAFT.matches(currentPptStatus)) {
            return true;
        }
        return (currentPptStatus == null || currentPptStatus.isBlank())
                && PptStageEnum.OUTLINE.matches(currentPptStage);
    }

    /**
     * 解析文本中显式指明的任务编号（如 {@code #2}、{@code #2 换成深蓝科技}、{@code /web publish #2 v1}）；
     * 不匹配或非正整数时返回 {@code null}。
     */
    public static Integer parseExplicitTaskSeq(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return null;
        }
        Matcher matcher = EXPLICIT_TASK_SEQ_PATTERN.matcher(rawText);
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

    private static boolean matchesPptOutlineContinuation(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (String guard : NEW_TASK_GUARD_KEYWORDS) {
            if (lower.contains(guard)) {
                return false;
            }
        }
        if ("好".equals(lower) || "生成".equals(lower)) {
            return true;
        }
        for (String kw : OUTLINE_CONFIRM_KEYWORDS) {
            if (containsKeyword(lower, kw)) {
                return true;
            }
        }
        for (String kw : OUTLINE_EDIT_KEYWORDS) {
            if (lower.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsKeyword(String lowerText, String keyword) {
        if (keyword.chars().allMatch(ch -> ch < 128)) {
            // 英文短词采用词边界校验，避免 "good" 误匹配 "go" 或 "booking" 误匹配 "ok"
            int idx = lowerText.indexOf(keyword);
            while (idx >= 0) {
                boolean leftOk = idx == 0 || !Character.isLetterOrDigit(lowerText.charAt(idx - 1));
                int end = idx + keyword.length();
                boolean rightOk = end == lowerText.length() || !Character.isLetterOrDigit(lowerText.charAt(end));
                if (leftOk && rightOk) {
                    return true;
                }
                idx = lowerText.indexOf(keyword, idx + 1);
            }
            return false;
        }
        return lowerText.contains(keyword);
    }
}
