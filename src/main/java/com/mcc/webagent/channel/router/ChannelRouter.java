package com.mcc.webagent.channel.router;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.channel.util.ChannelContextFormatter;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelRouteActionEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.po.ChannelTaskEventPO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * IM 渠道唯一统一路由器（0ms 扁平指令 / 显式 {@code #编号} / 唯一大纲确认 + Slow Path 轻量非思考 LLM 意图分类）：
 * <ul>
 *   <li>仅保留 7 个扁平一级指令：{@code /bind}、{@code /help}、{@code /new}、{@code /tasks}、{@code /ppt}、{@code /web}、{@code /publish}；</li>
 *   <li>显式 {@code #编号} 指向活跃 {@code WEB_APP} 且附简洁发布意图时直通 {@code PUBLISH_WEB_APP}，避免误触发耗时重建；</li>
 *   <li>Slow Path 使用 {@link AgentPromptConstant#CHANNEL_ROUTER_SYSTEM_PROMPT}，显式关闭思考与联网，所有建议均由程序硬校验。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ChannelRouter {


    private static final int OUTLINE_STICKY_MINUTES = 15;
    private static final int SHORT_INTENT_MAX_CHARS = 12;
    private static final int ROUTER_MAX_TOKENS = 256;
    private static final int ROUTER_TRUNK_SUMMARY_MAX_CHARS = 1200;
    private static final int ROUTER_ACTIVITY_MAX_CHARS = 800;
    private static final int MAX_RAW_JSON_LOG_CHARS = 240;

    private static final Pattern LEADING_TASK_SEQ_PATTERN = Pattern.compile("^[#＃](\\d+)(?:\\s+(.*))?$", Pattern.DOTALL);
    private static final Pattern OPTIONAL_TASK_SEQ_PATTERN = Pattern.compile("^[#＃]?(\\d+)$");
    private static final Pattern CLARIFY_SEQ_PATTERN = Pattern.compile("^(?:[#＃]|第\\s*)?(\\d+)(?:\\s*个)?$");
    private static final Pattern TRAILING_PUNCTUATION_PATTERN = Pattern.compile("[。！!~～.？?]+$");

    private static final Set<String> OUTLINE_CONFIRM_TOKENS = Set.of(
            "确认", "确认生成", "开始生成", "生成", "可以", "好的", "ok", "yes");
    private static final List<String> STOP_INTENT_WORDS = List.of(
            "停止", "关闭", "关掉", "取消", "暂停", "终止", "别做了", "不用做了", "stop", "cancel");
    private static final List<String> EDIT_OVERRIDE_WORDS = List.of(
            "按钮", "文案", "改成", "修改", "调整", "加上", "新增", "删除");

    private final ModelFactory modelFactory;
    private final WebAgentProperties properties;

    @Qualifier("jackson2ObjectMapper")
    private final ObjectMapper jackson2;

    /** 前置快速识别无需鉴权的指令（空消息、{@code /bind}、{@code /help}）；未命中返回 {@code null}。 */
    public ChannelRouteDecision parseQuickCommand(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return ChannelRouteDecision.of(ChannelRouteActionEnum.HELP);
        }
        ChannelRouteDecision slash = matchSlashCommand(rawText.trim());
        return (slash != null && (slash.action() == ChannelRouteActionEnum.BIND || slash.action() == ChannelRouteActionEnum.HELP))
                ? slash : null;
    }

    /** 执行完整 IM 路由（0ms Fast Path 优先，未命中且允许时再走轻量非思考 LLM 分类）。 */
    public ChannelRouteDecision route(
            String rawText,
            ChannelChatScopeEnum scope,
            boolean allowLlmRouter,
            List<ChannelTaskPO> recentTasks,
            List<ChatMessagePO> recentTrunkMessages) {
        return route(rawText, scope, allowLlmRouter, recentTasks, recentTrunkMessages, Collections.emptyList());
    }

    /** 执行完整 IM 路由（含跨分支近期活动事件流注入，提升连续修改与完成后的上下文感知准确率）。 */
    public ChannelRouteDecision route(
            String rawText,
            ChannelChatScopeEnum scope,
            boolean allowLlmRouter,
            List<ChannelTaskPO> recentTasks,
            List<ChatMessagePO> recentTrunkMessages,
            List<ChannelTaskEventPO> recentEvents) {
        String scopeCode = scope != null ? scope.getCode() : "dm";
        int taskCount = recentTasks != null ? recentTasks.size() : 0;
        if (rawText == null || rawText.isBlank()) {
            return logFastDecision(scopeCode, taskCount, ChannelRouteDecision.of(ChannelRouteActionEnum.HELP));
        }
        String trimmed = rawText.trim();
        ChannelRouteDecision slash = matchSlashCommand(trimmed);
        if (slash != null) {
            return logFastDecision(scopeCode, taskCount, slash);
        }

        Map<Integer, ChannelTaskPO> tasksBySeq = indexActiveTasks(recentTasks);
        ChannelRouteDecision seqDecision = matchLeadingTaskSeq(trimmed, tasksBySeq);
        if (seqDecision != null) {
            return logFastDecision(scopeCode, taskCount, seqDecision);
        }

        ChannelTaskPO uniqueOutline = findUniqueRecentOutlineDraft(recentTasks);
        if (uniqueOutline != null && uniqueOutline.getTaskSeq() != null && isExactOutlineConfirm(trimmed)) {
            return logFastDecision(scopeCode, taskCount, ChannelRouteDecision.continueTask(uniqueOutline.getTaskSeq(), trimmed));
        }

        WebAgentProperties.Channel.Router routerCfg = properties.getChannel().getRouter();
        if (!allowLlmRouter || routerCfg == null || !routerCfg.isEnabled()) {
            return logFastDecision(scopeCode, taskCount, ChannelRouteDecision.directChat(trimmed));
        }
        return classifyWithLlm(trimmed, scope, routerCfg, recentTasks, recentTrunkMessages, recentEvents, tasksBySeq);
    }

    /** 在 120s CLARIFY 反问态下解析用户简短回复命中的候选任务编号（支持 {@code #1}、{@code 1}、{@code 第1个} 或唯一标题关键词）。 */
    public static Integer matchClarifyCandidate(String replyText, List<Integer> candidateSeqs, List<ChannelTaskPO> recentTasks) {
        if (replyText == null || replyText.isBlank() || candidateSeqs == null || candidateSeqs.isEmpty()) {
            return null;
        }
        String trimmed = replyText.trim();
        Matcher seqMatcher = CLARIFY_SEQ_PATTERN.matcher(trimmed);
        if (seqMatcher.matches()) {
            Integer parsed = parsePositiveInt(seqMatcher.group(1));
            if (parsed != null && candidateSeqs.contains(parsed)) {
                return parsed;
            }
        }
        if (recentTasks == null || recentTasks.isEmpty()) {
            return null;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        Integer matchedSeq = null;
        for (ChannelTaskPO task : recentTasks) {
            if (task == null || task.getTaskSeq() == null || !candidateSeqs.contains(task.getTaskSeq())) {
                continue;
            }
            String title = task.getTitle() != null ? task.getTitle().trim().toLowerCase(Locale.ROOT) : "";
            if (!title.isEmpty() && (title.contains(lower) || lower.contains(title))) {
                if (matchedSeq != null) {
                    return null;
                }
                matchedSeq = task.getTaskSeq();
            }
        }
        return matchedSeq;
    }

    private static ChannelRouteDecision matchSlashCommand(String trimmed) {
        if (!trimmed.startsWith("/")) {
            return null;
        }
        String[] parts = trimmed.split("\\s+", 2);
        String arg = parts.length > 1 ? parts[1].trim() : "";
        return switch (parts[0].toLowerCase(Locale.ROOT)) {
            case "/bind" -> ChannelRouteDecision.of(ChannelRouteActionEnum.BIND, arg);
            case "/help" -> ChannelRouteDecision.of(ChannelRouteActionEnum.HELP);
            case "/new" -> ChannelRouteDecision.of(ChannelRouteActionEnum.NEW_CHAT);
            case "/tasks" -> ChannelRouteDecision.of(ChannelRouteActionEnum.LIST_TASKS);
            case "/ppt" -> ChannelRouteDecision.of(ChannelRouteActionEnum.START_PPT, arg);
            case "/web" -> ChannelRouteDecision.of(ChannelRouteActionEnum.START_WEB_APP, arg);
            case "/publish" -> ChannelRouteDecision.publishWebApp(parseOptionalTaskSeq(arg), arg);
            case "/stop" -> ChannelRouteDecision.stopTask(parseOptionalTaskSeq(arg), arg);
            default -> null;
        };
    }

    private static ChannelRouteDecision matchLeadingTaskSeq(String trimmed, Map<Integer, ChannelTaskPO> tasksBySeq) {
        Matcher m = LEADING_TASK_SEQ_PATTERN.matcher(trimmed);
        Integer seq = m.matches() ? parsePositiveInt(m.group(1)) : null;
        ChannelTaskPO target = seq != null ? tasksBySeq.get(seq) : null;
        if (target == null) {
            return null;
        }
        String remainder = m.group(2) != null ? m.group(2).trim() : "";
        if (!remainder.isEmpty() && isShortStopIntent(remainder)) {
            return ChannelRouteDecision.stopTask(seq, "");
        }
        if (!remainder.isEmpty() && AgentModeEnum.WEB_APP.matches(target.getMode()) && isShortPublishIntent(remainder)) {
            return ChannelRouteDecision.publishWebApp(seq, "");
        }
        return ChannelRouteDecision.continueTask(seq, remainder);
    }

    private static boolean isShortStopIntent(String text) {
        if (text == null || text.isBlank() || text.length() > SHORT_INTENT_MAX_CHARS) {
            return false;
        }
        String lower = text.trim().toLowerCase(Locale.ROOT);
        return STOP_INTENT_WORDS.stream().anyMatch(lower::contains)
                && EDIT_OVERRIDE_WORDS.stream().noneMatch(lower::contains);
    }

    private static boolean isShortPublishIntent(String text) {
        if (text == null || text.isBlank() || text.length() > SHORT_INTENT_MAX_CHARS) {
            return false;
        }
        String lower = text.trim().toLowerCase(Locale.ROOT);
        boolean hasPublish = lower.contains("发布") || lower.contains("上线") || lower.contains("publish");
        return hasPublish && EDIT_OVERRIDE_WORDS.stream().noneMatch(lower::contains);
    }

    private static boolean isExactOutlineConfirm(String trimmed) {
        return OUTLINE_CONFIRM_TOKENS.contains(
                TRAILING_PUNCTUATION_PATTERN.matcher(trimmed).replaceAll("").trim().toLowerCase(Locale.ROOT));
    }

    private static ChannelTaskPO findUniqueRecentOutlineDraft(List<ChannelTaskPO> recentTasks) {
        if (recentTasks == null || recentTasks.isEmpty()) {
            return null;
        }
        OffsetDateTime cutoff = OffsetDateTime.now().minusMinutes(OUTLINE_STICKY_MINUTES);
        ChannelTaskPO match = null;
        for (ChannelTaskPO task : recentTasks) {
            if (task == null || Boolean.TRUE.equals(task.getArchived())
                    || !AgentModeEnum.PPT.matches(task.getMode())
                    || !ChannelTaskStatusEnum.OUTLINE_DRAFT.matches(task.getStatus())
                    || (task.getUpdatedAt() != null && task.getUpdatedAt().isBefore(cutoff))) {
                continue;
            }
            if (match != null) {
                return null;
            }
            match = task;
        }
        return match;
    }

    private ChannelRouteDecision classifyWithLlm(
            String userText,
            ChannelChatScopeEnum scope,
            WebAgentProperties.Channel.Router routerCfg,
            List<ChannelTaskPO> recentTasks,
            List<ChatMessagePO> recentTrunkMessages,
            List<ChannelTaskEventPO> recentEvents,
            Map<Integer, ChannelTaskPO> tasksBySeq) {
        String slotName = resolveRouterSlot(routerCfg);
        if (slotName == null) {
            log.warn("未找到可用 IM Router 模型槽位，降级 DIRECT_CHAT");
            return ChannelRouteDecision.directChat(userText);
        }

        int timeoutSec = Math.max(1, routerCfg.getTimeoutSeconds());
        String rawOutput;
        try {
            Model model = modelFactory.getModel(slotName);
            List<Msg> messages = List.of(
                    Msg.builder().role(MsgRole.SYSTEM).textContent(AgentPromptConstant.CHANNEL_ROUTER_SYSTEM_PROMPT).build(),
                    Msg.builder().role(MsgRole.USER).textContent(
                            buildUserPrompt(userText, scope, recentTasks, recentTrunkMessages, recentEvents)).build());
            GenerateOptions options = GenerateOptions.builder()
                    .temperature(0.0)
                    .maxTokens(ROUTER_MAX_TOKENS)
                    .additionalBodyParam("enable_thinking", Boolean.FALSE)
                    .additionalBodyParam("enable_search", Boolean.FALSE)
                    .build();
            StringBuilder sb = new StringBuilder(256);
            model.stream(messages, Collections.emptyList(), options)
                    .timeout(Duration.ofSeconds(timeoutSec))
                    .doOnNext(resp -> {
                        if (resp != null && resp.getContent() != null) {
                            for (ContentBlock cb : resp.getContent()) {
                                if (cb instanceof TextBlock tb && tb.getText() != null) {
                                    sb.append(tb.getText());
                                }
                            }
                        }
                    })
                    .blockLast(Duration.ofSeconds(timeoutSec + 1L));
            rawOutput = sb.toString();
        } catch (Exception e) {
            log.warn("IM Slow Path Router 调用异常或超时（降级 DIRECT_CHAT）：slot={}, error={}", slotName, e.getMessage());
            return ChannelRouteDecision.directChat(userText);
        }
        ChannelRouteDecision decision = parseAndGuard(rawOutput, userText, tasksBySeq);
        log.info("IM 路由完成：scope={}, path=LLM, slot={}, tasks={}, rawJson={}, action={}, targetSeq={}",
                scope != null ? scope.getCode() : "dm",
                slotName,
                recentTasks != null ? recentTasks.size() : 0,
                truncateForLog(rawOutput),
                decision.action(),
                decision.targetTaskSeq());
        return decision;
    }

    private String resolveRouterSlot(WebAgentProperties.Channel.Router routerCfg) {
        String configured = routerCfg.getModelSlot();
        if (configured != null && !configured.isBlank() && modelFactory.hasSlot(configured.trim())) {
            return configured.trim();
        }
        if (modelFactory.hasSlot(ModelSlotEnum.MEMORY.getCode())) {
            return ModelSlotEnum.MEMORY.getCode();
        }
        return modelFactory.hasSlot(ModelSlotEnum.CHAT.getCode()) ? ModelSlotEnum.CHAT.getCode() : null;
    }

    private static String buildUserPrompt(
            String userText,
            ChannelChatScopeEnum scope,
            List<ChannelTaskPO> recentTasks,
            List<ChatMessagePO> recentTrunkMessages,
            List<ChannelTaskEventPO> recentEvents) {
        String ledger = ChannelContextFormatter.formatTaskLedgerForRouter(recentTasks);
        String activity = ChannelContextFormatter.formatRecentActivityForRouter(recentEvents, ROUTER_ACTIVITY_MAX_CHARS);
        String trunk = ChannelContextFormatter.formatRecentTrunkMessagesForRouter(recentTrunkMessages, ROUTER_TRUNK_SUMMARY_MAX_CHARS);
        StringBuilder sb = new StringBuilder(512);
        sb.append("聊天场景：").append(scope == ChannelChatScopeEnum.GROUP ? "GROUP（群聊）" : "DM（私聊）").append('\n');
        sb.append("近期任务账本：\n").append(ledger.isEmpty() ? "（无活跃任务）" : ledger).append('\n');
        if (!activity.isEmpty()) {
            sb.append("近期分支活动：\n").append(activity).append('\n');
        }
        sb.append("主干近期对话：\n").append(trunk.isEmpty() ? "（无近期对话）" : trunk).append('\n');
        sb.append("用户最新消息：\n").append(userText);
        return sb.toString();
    }

    private ChannelRouteDecision parseAndGuard(String rawOutput, String userText, Map<Integer, ChannelTaskPO> tasksBySeq) {
        String jsonText = extractJsonPayload(rawOutput);
        if (jsonText == null) {
            log.warn("IM Slow Path Router 返回非 JSON 文本，降级 DIRECT_CHAT");
            return ChannelRouteDecision.directChat(userText);
        }
        JsonNode root;
        try {
            root = jackson2.readTree(jsonText);
        } catch (Exception e) {
            log.warn("IM Slow Path Router JSON 解析失败（降级 DIRECT_CHAT）：{}", e.getMessage());
            return ChannelRouteDecision.directChat(userText);
        }
        if (root == null || !root.isObject()) {
            return ChannelRouteDecision.directChat(userText);
        }

        ChannelRouteActionEnum action = ChannelRouteActionEnum.fromCode(root.path("action").asText(null))
                .orElse(ChannelRouteActionEnum.DIRECT_CHAT);
        Integer targetSeq = parsePositiveIntNode(root.get("targetTaskSeq"));
        boolean lowConfidence = "low".equalsIgnoreCase(root.path("confidence").asText("").trim());
        List<Integer> rawCandidates = parseCandidateSeqs(root);
        String rawQuestion = root.path("clarifyQuestion").asText(null);
        String clarifyQuestion = (rawQuestion == null || rawQuestion.isBlank()) ? null : rawQuestion.trim();
        String rawClarifyAction = root.path("clarifyAction").asText(null);
        ChannelRouteActionEnum clarifyAction = ChannelRouteActionEnum.PUBLISH_WEB_APP.matches(rawClarifyAction)
                ? ChannelRouteActionEnum.PUBLISH_WEB_APP
                : (ChannelRouteActionEnum.STOP_TASK.matches(rawClarifyAction)
                        ? ChannelRouteActionEnum.STOP_TASK
                        : ChannelRouteActionEnum.CONTINUE_TASK);

        return switch (action) {
            case START_PPT, START_WEB_APP -> lowConfidence
                    ? ChannelRouteDecision.directChat(userText) : ChannelRouteDecision.of(action, userText);
            case CONTINUE_TASK -> (!lowConfidence && targetSeq != null && tasksBySeq.containsKey(targetSeq))
                    ? ChannelRouteDecision.continueTask(targetSeq, userText) : ChannelRouteDecision.directChat(userText);
            case PUBLISH_WEB_APP -> guardPublishDecision(lowConfidence, targetSeq, userText, tasksBySeq);
            case STOP_TASK -> guardStopDecision(lowConfidence, targetSeq, userText, tasksBySeq);
            case CLARIFY -> {
                List<Integer> valid = rawCandidates.stream().filter(tasksBySeq::containsKey).distinct().toList();
                yield valid.size() >= 2
                        ? ChannelRouteDecision.clarify(valid, clarifyQuestion, clarifyAction)
                        : ChannelRouteDecision.directChat(userText);
            }
            default -> ChannelRouteDecision.directChat(userText);
        };
    }

    private static ChannelRouteDecision guardStopDecision(
            boolean lowConfidence, Integer targetSeq, String userText, Map<Integer, ChannelTaskPO> tasksBySeq) {
        if (lowConfidence) {
            return ChannelRouteDecision.directChat(userText);
        }
        if (targetSeq != null && tasksBySeq.containsKey(targetSeq)) {
            return ChannelRouteDecision.stopTask(targetSeq, "");
        }
        List<Integer> runningSeqs = tasksBySeq.values().stream()
                .filter(t -> ChannelTaskStatusEnum.RUNNING.matches(t.getStatus()))
                .map(ChannelTaskPO::getTaskSeq)
                .sorted()
                .toList();
        if (runningSeqs.size() >= 2) {
            return ChannelRouteDecision.clarify(
                    runningSeqs, "当前有多个正在运行中的任务，请问你要停止哪一个？", ChannelRouteActionEnum.STOP_TASK);
        }
        if (targetSeq == null) {
            return ChannelRouteDecision.stopTask(runningSeqs.isEmpty() ? null : runningSeqs.get(0), "");
        }
        return ChannelRouteDecision.directChat(userText);
    }

    private ChannelRouteDecision logFastDecision(String scopeCode, int taskCount, ChannelRouteDecision decision) {
        log.info("IM 路由完成：scope={}, path=FAST, tasks={}, action={}, targetSeq={}",
                scopeCode, taskCount, decision.action(), decision.targetTaskSeq());
        return decision;
    }

    private static String truncateForLog(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String singleLine = raw.replaceAll("[\\r\\n]+", " ").trim();
        return singleLine.length() <= MAX_RAW_JSON_LOG_CHARS
                ? singleLine
                : singleLine.substring(0, MAX_RAW_JSON_LOG_CHARS) + "…";
    }

    private static ChannelRouteDecision guardPublishDecision(
            boolean lowConfidence, Integer targetSeq, String userText, Map<Integer, ChannelTaskPO> tasksBySeq) {
        if (lowConfidence) {
            return ChannelRouteDecision.directChat(userText);
        }
        if (targetSeq != null) {
            ChannelTaskPO target = tasksBySeq.get(targetSeq);
            if (target != null && AgentModeEnum.WEB_APP.matches(target.getMode())) {
                return ChannelRouteDecision.publishWebApp(targetSeq, "");
            }
        }
        List<Integer> webSeqs = tasksBySeq.values().stream()
                .filter(t -> AgentModeEnum.WEB_APP.matches(t.getMode()))
                .map(ChannelTaskPO::getTaskSeq)
                .sorted()
                .toList();
        if (targetSeq == null && webSeqs.size() == 1) {
            return ChannelRouteDecision.publishWebApp(webSeqs.get(0), "");
        }
        if (webSeqs.size() >= 2) {
            return ChannelRouteDecision.clarify(webSeqs, "当前有多个网页应用任务，请问你要发布哪一个？", ChannelRouteActionEnum.PUBLISH_WEB_APP);
        }
        return ChannelRouteDecision.directChat(userText);
    }

    private static Map<Integer, ChannelTaskPO> indexActiveTasks(List<ChannelTaskPO> tasks) {
        if (tasks == null || tasks.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Integer, ChannelTaskPO> map = new LinkedHashMap<>();
        for (ChannelTaskPO t : tasks) {
            if (t != null && t.getTaskSeq() != null && t.getTaskSeq() > 0 && !Boolean.TRUE.equals(t.getArchived())) {
                map.putIfAbsent(t.getTaskSeq(), t);
            }
        }
        return map;
    }

    private static String extractJsonPayload(String rawOutput) {
        if (rawOutput == null || rawOutput.isBlank()) {
            return null;
        }
        int start = rawOutput.indexOf('{');
        int end = rawOutput.lastIndexOf('}');
        return (start >= 0 && end > start) ? rawOutput.substring(start, end + 1) : null;
    }

    private static Integer parseOptionalTaskSeq(String arg) {
        if (arg == null || arg.isBlank()) {
            return null;
        }
        Matcher m = OPTIONAL_TASK_SEQ_PATTERN.matcher(arg.trim());
        return m.matches() ? parsePositiveInt(m.group(1)) : null;
    }

    private static Integer parsePositiveInt(String digits) {
        try {
            int val = Integer.parseInt(digits);
            return val > 0 ? val : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer parsePositiveIntNode(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isIntegralNumber()) {
            int val = node.asInt(-1);
            return val > 0 ? val : null;
        }
        return node.isTextual() ? parseOptionalTaskSeq(node.asText("")) : null;
    }

    private static List<Integer> parseCandidateSeqs(JsonNode root) {
        JsonNode arr = root.has("clarifyCandidates") && root.get("clarifyCandidates").isArray()
                ? root.get("clarifyCandidates") : root.get("clarifyCandidateSeqs");
        if (arr == null || !arr.isArray()) {
            return Collections.emptyList();
        }
        List<Integer> list = new ArrayList<>();
        arr.forEach(item -> {
            Integer seq = parsePositiveIntNode(item);
            if (seq != null) {
                list.add(seq);
            }
        });
        return list.stream().filter(Objects::nonNull).toList();
    }
}
