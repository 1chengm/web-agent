package com.mcc.webagent.channel.util;

import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.enums.MessageBlockTypeEnum;
import com.mcc.webagent.common.enums.MessageRoleEnum;
import com.mcc.webagent.model.po.ChannelTaskEventPO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.po.ChatMessagePO;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * IM 主干-分支上下文格式化与任务账本渲染纯工具类：
 * <ul>
 *   <li>{@link #formatRecentTrunkContext}：新建任务分支时 Inline 注入主干近期原始对话（保留 {@code [发言人]} 标签，超长优先保留最新消息）；</li>
 *   <li>{@link #formatRecentTrunkDelta}：续接既有任务分支时注入上次执行后的主干增量消息；</li>
 *   <li>{@link #formatRecentTrunkMessagesForRouter}：为 Slow Path 轻量 Router 提供无 XML 包装的紧凑对话窗口；</li>
 *   <li>{@link #formatTaskLedgerForRouter} &amp; {@link #formatTaskListForUser}：分别面向 Router 模型与终端用户格式化 {@code channel_task} 账本。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-05
 */
public final class ChannelContextFormatter {

    private static final String OPEN_TRUNK_CONTEXT_TAG = "<channel_recent_context>\n";
    private static final String CLOSE_TRUNK_CONTEXT_TAG = "\n</channel_recent_context>\n\n";
    private static final String OPEN_TRUNK_DELTA_TAG = "<recent_trunk_delta>\n";
    private static final String CLOSE_TRUNK_DELTA_TAG = "\n</recent_trunk_delta>\n\n";
    private static final String OPEN_RECENT_TASKS_TAG = "<recent_channel_tasks>\n";
    private static final String CLOSE_RECENT_TASKS_TAG = "\n</recent_channel_tasks>\n\n";
    private static final String OPEN_RECENT_ACTIVITY_TAG = "<recent_channel_activity>\n";
    private static final String CLOSE_RECENT_ACTIVITY_TAG = "\n</recent_channel_activity>\n\n";

    private static final DateTimeFormatter EVENT_TIME_FORMATTER =
            DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
    private static final int DEFAULT_ACTIVITY_MAX_CHARS = 1000;
    private static final int MAX_ACTIVITY_SUMMARY_CHARS = 140;

    private static final String SPEAKER_PREFIX_OPEN = "[发言人: ";
    private static final String SPEAKER_PREFIX_CLOSE = "] ";
    private static final String USER_LABEL_PREFIX = "用户: ";
    private static final String ASSISTANT_LABEL_PREFIX = "助手: ";
    private static final String ELLIPSIS = "…";

    private static final int DEFAULT_INLINE_MAX_CHARS = 3000;
    private static final int DEFAULT_DELTA_MAX_CHARS = 1200;
    private static final int MAX_USER_SUMMARY_CHARS = 80;
    private static final int MAX_ROUTER_SUMMARY_CHARS = 120;
    private static final String EMPTY_USER_TASK_LIST_HINT =
            "当前聊天窗口暂无活跃任务，可直接发送 /ppt <主题> 或 /web <需求> 开启创作。";

    private ChannelContextFormatter() {
    }

    /**
     * 将主干会话近期消息按时间正序格式化为 {@code <channel_recent_context>...</channel_recent_context>}，
     * 保留 {@code sender} 块中的 {@code [发言人: xxx]} 标签，超出 {@code maxChars} 时优先保留最新消息并安全截断。
     */
    public static String formatRecentTrunkContext(List<ChatMessagePO> messages, int maxChars) {
        int budget = maxChars > 0 ? maxChars : DEFAULT_INLINE_MAX_CHARS;
        return formatWrappedBlock(messages, budget, OPEN_TRUNK_CONTEXT_TAG, CLOSE_TRUNK_CONTEXT_TAG);
    }

    /**
     * 将主干会话在某消息 ID 之后的增量消息格式化为 {@code <recent_trunk_delta>...</recent_trunk_delta>}；
     * 无有效增量时返回空字符串。
     */
    public static String formatRecentTrunkDelta(List<ChatMessagePO> deltaMessages, int maxChars) {
        int budget = maxChars > 0 ? maxChars : DEFAULT_DELTA_MAX_CHARS;
        return formatWrappedBlock(deltaMessages, budget, OPEN_TRUNK_DELTA_TAG, CLOSE_TRUNK_DELTA_TAG);
    }

    /**
     * 将主干近期消息格式化为纯文本行（供 Slow Path Router 分类提示词消费，无外层 XML 标签）。
     */
    public static String formatRecentTrunkMessagesForRouter(List<ChatMessagePO> messages, int maxChars) {
        int budget = maxChars > 0 ? maxChars : DEFAULT_DELTA_MAX_CHARS;
        return formatLinesNewestFirst(messages, budget);
    }

    /**
     * 将当前窗口近期活跃任务账本包装为 {@code <recent_channel_tasks>...</recent_channel_tasks>}，
     * 供常驻主干 {@code CHAT} 轮次作为即时上下文前缀注入（单一真相源，零状态污染）。
     */
    public static String formatRecentTasksForTrunk(List<ChannelTaskPO> tasks) {
        String ledger = formatTaskLedgerForRouter(tasks);
        if (ledger.isEmpty()) {
            return "";
        }
        return OPEN_RECENT_TASKS_TAG + ledger + CLOSE_RECENT_TASKS_TAG;
    }

    /**
     * 将当前窗口近期跨分支控制面活动事件流包装为 {@code <recent_channel_activity>...</recent_channel_activity>}，
     * 供主干 {@code CHAT} 即时感知各分支刚收到的指令与交付动态（超出预算时优先保留最新事件）。
     */
    public static String formatRecentActivityForTrunk(List<ChannelTaskEventPO> events, int maxChars) {
        int budget = maxChars > 0 ? maxChars : DEFAULT_ACTIVITY_MAX_CHARS;
        int overhead = OPEN_RECENT_ACTIVITY_TAG.length() + CLOSE_RECENT_ACTIVITY_TAG.length();
        int bodyBudget = budget > overhead ? (budget - overhead) : Math.max(1, budget);
        String body = formatRecentActivityForRouter(events, bodyBudget);
        if (body.isEmpty()) {
            return "";
        }
        return OPEN_RECENT_ACTIVITY_TAG + body + CLOSE_RECENT_ACTIVITY_TAG;
    }

    /**
     * 将窗口近期跨分支活动事件渲染为紧凑纯文本时间线（供 Slow Path Router 与主干活动流共用，优先保留最新事件）。
     */
    public static String formatRecentActivityForRouter(List<ChannelTaskEventPO> events, int maxChars) {
        if (events == null || events.isEmpty()) {
            return "";
        }
        int budget = maxChars > 0 ? maxChars : DEFAULT_ACTIVITY_MAX_CHARS;
        List<String> lines = new ArrayList<>(events.size());
        for (ChannelTaskEventPO event : events) {
            if (event == null || event.getTaskSeq() == null) {
                continue;
            }
            String summary = safeSingleLine(event.getSummary(), "");
            if (summary.isEmpty()) {
                continue;
            }
            StringBuilder line = new StringBuilder(128);
            if (event.getCreatedAt() != null) {
                line.append('[').append(EVENT_TIME_FORMATTER.format(event.getCreatedAt())).append("] ");
            }
            line.append('#').append(event.getTaskSeq())
                    .append('(').append(resolveRouterModeLabel(event.getMode())).append(") ")
                    .append(resolveEventLabel(event.getEventType()));
            if (event.getActorLabel() != null && !event.getActorLabel().isBlank()) {
                line.append('[').append(safeSingleLine(event.getActorLabel(), "")).append(']');
            }
            line.append("：").append(truncateWithEllipsis(summary, MAX_ACTIVITY_SUMMARY_CHARS));
            lines.add(line.toString());
        }
        if (lines.isEmpty()) {
            return "";
        }
        List<String> keptReverse = new ArrayList<>(lines.size());
        int used = 0;
        for (int i = lines.size() - 1; i >= 0; i--) {
            String line = lines.get(i);
            int sep = keptReverse.isEmpty() ? 0 : 1;
            if (used + sep + line.length() <= budget) {
                keptReverse.add(line);
                used += sep + line.length();
            } else if (keptReverse.isEmpty()) {
                keptReverse.add(truncateWithEllipsis(line, budget));
                break;
            } else {
                break;
            }
        }
        Collections.reverse(keptReverse);
        return String.join("\n", keptReverse);
    }

    private static String resolveEventLabel(String eventType) {
        return ChannelTaskEventTypeEnum.fromCode(eventType)
                .map(ChannelTaskEventTypeEnum::getDisplayLabel)
                .orElse(eventType != null && !eventType.isBlank() ? eventType.trim() : "动态");
    }

    /**
     * 为 Slow Path 轻量 Router 生成紧凑的任务账本清单（每行 {@code #seq | MODE | title | STATUS | ...}）。
     */
    public static String formatTaskLedgerForRouter(List<ChannelTaskPO> tasks) {
        if (tasks == null || tasks.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (ChannelTaskPO task : tasks) {
            if (task == null || task.getTaskSeq() == null || Boolean.TRUE.equals(task.getArchived())) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            String modeLabel = resolveRouterModeLabel(task.getMode());
            String title = safeSingleLine(task.getTitle(), "未命名任务");
            String status = task.getStatus() != null && !task.getStatus().isBlank()
                    ? task.getStatus().trim().toUpperCase(Locale.ROOT)
                    : ChannelTaskStatusEnum.RUNNING.getCode();
            sb.append('#').append(task.getTaskSeq())
                    .append(" | ").append(modeLabel)
                    .append(" | ").append(title)
                    .append(" | ").append(status);
            if (task.getCreatorLabel() != null && !task.getCreatorLabel().isBlank()) {
                sb.append(" | 发起人:").append(safeSingleLine(task.getCreatorLabel(), ""));
            }
            if (task.getLatestSummary() != null && !task.getLatestSummary().isBlank()) {
                sb.append(" | ").append(truncateWithEllipsis(
                        safeSingleLine(task.getLatestSummary(), ""), MAX_ROUTER_SUMMARY_CHARS));
            }
            if (task.getPublicUrl() != null && !task.getPublicUrl().isBlank()) {
                sb.append(" | 链接:").append(task.getPublicUrl().trim());
            }
        }
        return sb.toString();
    }

    /**
     * 为 {@code /tasks} 指令生成终端用户可读的任务列表卡片（含 {@code #seq}、模式中文名、状态标签、标题与已发布链接）。
     */
    public static String formatTaskListForUser(List<ChannelTaskPO> tasks) {
        if (tasks == null || tasks.isEmpty()) {
            return EMPTY_USER_TASK_LIST_HINT;
        }
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (ChannelTaskPO task : tasks) {
            if (task == null || task.getTaskSeq() == null) {
                continue;
            }
            if (count == 0) {
                sb.append("当前聊天窗口近期任务（可直接回复 #编号 续改，或 /publish #编号 发布）：\n");
            } else {
                sb.append('\n');
            }
            count++;
            String modeDisplay = resolveUserModeDisplay(task.getMode());
            String statusDisplay = ChannelTaskStatusEnum.fromCode(task.getStatus())
                    .map(ChannelTaskStatusEnum::getDisplayLabel)
                    .orElse(task.getStatus() != null ? task.getStatus() : "处理中");
            String title = safeSingleLine(task.getTitle(), "未命名任务");

            sb.append('#').append(task.getTaskSeq())
                    .append(" [").append(modeDisplay).append("] ")
                    .append(title)
                    .append(" · ").append(statusDisplay);
            if (task.getLatestSummary() != null && !task.getLatestSummary().isBlank()) {
                sb.append("（").append(truncateWithEllipsis(
                        safeSingleLine(task.getLatestSummary(), ""), MAX_USER_SUMMARY_CHARS)).append('）');
            }
            if (task.getPublicUrl() != null && !task.getPublicUrl().isBlank()) {
                sb.append("\n  公开链接：").append(task.getPublicUrl().trim());
            }
        }
        return count > 0 ? sb.toString() : EMPTY_USER_TASK_LIST_HINT;
    }

    private static String formatWrappedBlock(
            List<ChatMessagePO> messages,
            int maxChars,
            String openTag,
            String closeTag) {
        int overhead = openTag.length() + closeTag.length();
        int bodyBudget = maxChars > overhead ? (maxChars - overhead) : Math.max(1, maxChars);
        String body = formatLinesNewestFirst(messages, bodyBudget);
        if (body.isEmpty()) {
            return "";
        }
        return openTag + body + closeTag;
    }

    private static String formatLinesNewestFirst(List<ChatMessagePO> messages, int bodyBudget) {
        if (messages == null || messages.isEmpty() || bodyBudget <= 0) {
            return "";
        }
        List<String> selectedNewestFirst = new ArrayList<>();
        int usedChars = 0;
        for (int i = messages.size() - 1; i >= 0; i--) {
            String line = formatSingleMessageLine(messages.get(i));
            if (line.isEmpty()) {
                continue;
            }
            if (selectedNewestFirst.isEmpty()) {
                if (line.length() > bodyBudget) {
                    selectedNewestFirst.add(truncateWithEllipsis(line, bodyBudget));
                    break;
                }
                selectedNewestFirst.add(line);
                usedChars = line.length();
            } else {
                int needed = 1 + line.length();
                if (usedChars + needed > bodyBudget) {
                    break;
                }
                selectedNewestFirst.add(line);
                usedChars += needed;
            }
        }
        if (selectedNewestFirst.isEmpty()) {
            return "";
        }
        Collections.reverse(selectedNewestFirst);
        return String.join("\n", selectedNewestFirst);
    }

    private static String formatSingleMessageLine(ChatMessagePO message) {
        if (message == null) {
            return "";
        }
        String text = extractText(message);
        if (text.isEmpty()) {
            return "";
        }
        if (MessageRoleEnum.USER.getCode().equalsIgnoreCase(message.getRole())) {
            String senderLabel = extractSenderLabel(message);
            if (!senderLabel.isEmpty()) {
                if (text.startsWith(SPEAKER_PREFIX_OPEN)) {
                    return text;
                }
                return SPEAKER_PREFIX_OPEN + senderLabel + SPEAKER_PREFIX_CLOSE + text;
            }
            return USER_LABEL_PREFIX + text;
        }
        if (MessageRoleEnum.ASSISTANT.getCode().equalsIgnoreCase(message.getRole())) {
            return ASSISTANT_LABEL_PREFIX + text;
        }
        return "";
    }

    private static String extractSenderLabel(ChatMessagePO message) {
        List<Map<String, Object>> blocks = message.getBlocks();
        if (blocks == null || blocks.isEmpty()) {
            return "";
        }
        for (Map<String, Object> block : blocks) {
            if (block != null
                    && MessageBlockTypeEnum.SENDER.matches(block.get("type"))
                    && block.get("label") != null) {
                String label = String.valueOf(block.get("label")).trim();
                if (!label.isEmpty()) {
                    return label;
                }
            }
        }
        return "";
    }

    private static String extractText(ChatMessagePO message) {
        List<Map<String, Object>> blocks = message.getBlocks();
        if (blocks != null && !blocks.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (Map<String, Object> block : blocks) {
                if (block != null
                        && MessageBlockTypeEnum.TEXT.matches(block.get("type"))
                        && block.get("text") != null) {
                    String piece = String.valueOf(block.get("text")).trim();
                    if (!piece.isEmpty()) {
                        if (!sb.isEmpty()) {
                            sb.append('\n');
                        }
                        sb.append(piece);
                    }
                }
            }
            if (!sb.isEmpty()) {
                return sb.toString().trim();
            }
        }
        return message.getTextPreview() != null ? message.getTextPreview().trim() : "";
    }

    private static String resolveRouterModeLabel(String modeCode) {
        if (AgentModeEnum.PPT.matches(modeCode)) {
            return "PPT";
        }
        if (AgentModeEnum.WEB_APP.matches(modeCode)) {
            return "WEB_APP";
        }
        return modeCode != null && !modeCode.isBlank() ? modeCode.trim().toUpperCase(Locale.ROOT) : "TASK";
    }

    private static String resolveUserModeDisplay(String modeCode) {
        if (AgentModeEnum.PPT.matches(modeCode)) {
            return "PPT";
        }
        if (AgentModeEnum.WEB_APP.matches(modeCode)) {
            return "网页应用";
        }
        return "任务";
    }

    private static String safeSingleLine(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        return raw.replaceAll("[\\r\\n]+", " ").trim();
    }

    private static String truncateWithEllipsis(String text, int maxLen) {
        if (text == null || maxLen <= 0) {
            return "";
        }
        if (text.length() <= maxLen) {
            return text;
        }
        if (maxLen == 1) {
            return ELLIPSIS;
        }
        return text.substring(0, maxLen - 1) + ELLIPSIS;
    }
}
