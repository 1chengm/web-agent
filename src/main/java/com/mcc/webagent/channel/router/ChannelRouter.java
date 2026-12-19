package com.mcc.webagent.channel.router;

import com.fasterxml.jackson.databind.JsonNode;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.manager.SkillRepositoryManager;
import io.agentscope.core.skill.AgentSkill;
import com.mcc.webagent.channel.util.ChannelContextFormatter;
import com.mcc.webagent.common.constant.AgentPromptConstant;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelRouteActionEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.util.JsonUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.param.ChannelRouteParam;
import com.mcc.webagent.model.po.ChannelTaskPO;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
    private static final int ROUTER_SKILL_DESC_MAX_CHARS = 80;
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
    private final SkillRepositoryManager skillRepositoryManager;

    /** 前置快速识别无需鉴权的指令（空消息、{@code /bind}、{@code /help}）；未命中返回 {@code null}。 */
    public ChannelRouteDecision parseQuickCommand(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return ChannelRouteDecision.of(ChannelRouteActionEnum.HELP);
        }
        ChannelRouteDecision slash = matchSlashCommand(rawText.trim());
        return (slash != null && (slash.action() == ChannelRouteActionEnum.BIND || slash.action() == ChannelRouteActionEnum.HELP))
                ? slash : null;
    }

    /**
     * 执行完整 IM 路由（0ms Fast Path 优先，未命中且允许时再走轻量非思考 LLM 分类）。
     * 全部路由信号收敛至 {@link ChannelRouteParam}，彻底消除套娃重载与长参数列表。
     */
    public ChannelRouteDecision route(ChannelRouteParam param) {
        if (param == null) {
            return ChannelRouteDecision.of(ChannelRouteActionEnum.HELP);
        }
        String rawText = param.getRawText();
        ChannelChatScopeEnum scope = param.getScope();
        List<ChannelTaskPO> recentTasks = param.getRecentTasks();
        List<String> attachedFilenames = param.getAttachedFilenames();

        String scopeCode = scope != null ? scope.getCode() : "dm";
        int taskCount = recentTasks != null ? recentTasks.size() : 0;
        boolean hasFiles = attachedFilenames != null && !attachedFilenames.isEmpty();
        if ((rawText == null || rawText.isBlank()) && !hasFiles) {
            return logFastDecision(scopeCode, taskCount, ChannelRouteDecision.of(ChannelRouteActionEnum.HELP));
        }
        String trimmed = rawText != null ? rawText.trim() : "";
        if (!trimmed.isEmpty()) {
            ChannelRouteDecision slash = matchSlashCommand(trimmed);
            if (slash != null) {
                return logFastDecision(scopeCode, taskCount, slash);
            }
        }

        Map<Integer, ChannelTaskPO> tasksBySeq = indexActiveTasks(recentTasks);
        if (!trimmed.isEmpty()) {
            ChannelRouteDecision seqDecision = matchLeadingTaskSeq(trimmed, tasksBySeq);
            if (seqDecision != null) {
                return logFastDecision(scopeCode, taskCount, seqDecision);
            }

            ChannelTaskPO uniqueOutline = findUniqueRecentOutlineDraft(recentTasks);
            if (uniqueOutline != null && uniqueOutline.getTaskSeq() != null && isExactOutlineConfirm(trimmed)) {
                return logFastDecision(scopeCode, taskCount, ChannelRouteDecision.continueTask(uniqueOutline.getTaskSeq(), trimmed));
            }
        }

        WebAgentProperties.Channel.Router routerCfg = properties.getChannel().getRouter();
        if (!param.isAllowLlmRouter() || routerCfg == null || !routerCfg.isEnabled()) {
            if (hasFiles && param.isAllowLlmRouter()) {
                return logFastDecision(scopeCode, taskCount, ChannelRouteDecision.of(
                        ChannelRouteActionEnum.START_TASK,
                        trimmed.isEmpty() ? "请帮我分析处理刚上传的文件" : trimmed));
            }
            return logFastDecision(scopeCode, taskCount, ChannelRouteDecision.directChat(trimmed));
        }
        return classifyWithLlm(
                trimmed.isEmpty() ? "我上传了文件，请帮我分析处理" : trimmed,
                param, routerCfg, tasksBySeq);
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
            case "/task" -> ChannelRouteDecision.of(ChannelRouteActionEnum.START_TASK, arg);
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
        if (!remainder.isEmpty() && isPublishableSiteTask(target) && isShortPublishIntent(remainder)) {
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
            ChannelRouteParam param,
            WebAgentProperties.Channel.Router routerCfg,
            Map<Integer, ChannelTaskPO> tasksBySeq) {
        String slotName = resolveRouterSlot(routerCfg);
        if (slotName == null) {
            log.warn("未找到可用 IM Router 模型槽位，降级 DIRECT_CHAT");
            return ChannelRouteDecision.directChat(userText);
        }

        int timeoutSec = Math.max(1, routerCfg.getTimeoutSeconds());
        String skillsSection = formatAvailableSkillsForRouter();
        String rawOutput;
        try {
            Model model = modelFactory.getModel(slotName);
            List<Msg> messages = List.of(
                    Msg.builder().role(MsgRole.SYSTEM).textContent(AgentPromptConstant.CHANNEL_ROUTER_SYSTEM_PROMPT).build(),
                    Msg.builder().role(MsgRole.USER).textContent(buildUserPrompt(userText, param, skillsSection)).build());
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
                param.getScope() != null ? param.getScope().getCode() : "dm",
                slotName,
                param.getRecentTasks() != null ? param.getRecentTasks().size() : 0,
                truncateForLog(rawOutput),
                decision.action(),
                decision.targetTaskSeq());
        return decision;
    }

    private String resolveRouterSlot(WebAgentProperties.Channel.Router routerCfg) {
        return modelFactory.resolveFirstAvailableSlot(
                routerCfg.getModelSlot(),
                ModelSlotEnum.MEMORY.getCode(),
                ModelSlotEnum.CHAT.getCode());
    }

    private static String buildUserPrompt(String userText, ChannelRouteParam param, String skillsSection) {
        String ledger = ChannelContextFormatter.formatTaskLedgerForRouter(param.getRecentTasks());
        String activity = ChannelContextFormatter.formatRecentActivityForRouter(param.getRecentEvents(), ROUTER_ACTIVITY_MAX_CHARS);
        String trunk = ChannelContextFormatter.formatRecentTrunkMessagesForRouter(param.getRecentTrunkMessages(), ROUTER_TRUNK_SUMMARY_MAX_CHARS);
        StringBuilder sb = new StringBuilder(512);
        sb.append("聊天场景：").append(param.getScope() == ChannelChatScopeEnum.GROUP ? "GROUP（群聊）" : "DM（私聊）").append('\n');
        if (skillsSection != null && !skillsSection.isBlank()) {
            sb.append("<available_skills>\n").append(skillsSection).append("\n</available_skills>\n");
        }
        List<String> attachedFilenames = param.getAttachedFilenames();
        if (attachedFilenames != null && !attachedFilenames.isEmpty()) {
            sb.append("<attached_files>\n").append(String.join(", ", attachedFilenames)).append("\n</attached_files>\n");
        }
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
            root = JsonUtils.readTree(jsonText);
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
            case START_PPT, START_TASK -> lowConfidence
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
            if (target != null && isPublishableSiteTask(target)) {
                return ChannelRouteDecision.publishWebApp(targetSeq, "");
            }
        }
        List<Integer> publishableSeqs = tasksBySeq.values().stream()
                .filter(ChannelRouter::isPublishableSiteTask)
                .map(ChannelTaskPO::getTaskSeq)
                .sorted()
                .toList();
        if (targetSeq == null && publishableSeqs.size() == 1) {
            return ChannelRouteDecision.publishWebApp(publishableSeqs.get(0), "");
        }
        if (publishableSeqs.size() >= 2) {
            return ChannelRouteDecision.clarify(publishableSeqs, "当前有多个网页应用任务，请问你要发布哪一个？", ChannelRouteActionEnum.PUBLISH_WEB_APP);
        }
        return ChannelRouteDecision.directChat(userText);
    }

    /**
     * 仅将已进入网页预览或发布态的 {@code TASK} 分支视为可发布站点，避免把纯脚本/数据分析任务误判为建站任务。
     */
    private static boolean isPublishableSiteTask(ChannelTaskPO task) {
        if (task == null || !AgentModeEnum.TASK.matches(task.getMode())) {
            return false;
        }
        return ChannelTaskStatusEnum.PREVIEW.matches(task.getStatus())
                || ChannelTaskStatusEnum.PUBLISHED.matches(task.getStatus());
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

    private String formatAvailableSkillsForRouter() {
        List<AgentSkill> skills = skillRepositoryManager.listEnabledSkills();
        if (skills == null || skills.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(skills.size() * 64);
        for (AgentSkill skill : skills) {
            String desc = skill.getDescription() != null
                    ? skill.getDescription().replaceAll("[\\r\\n]+", " ").trim()
                    : "";
            if (desc.length() > ROUTER_SKILL_DESC_MAX_CHARS) {
                desc = desc.substring(0, ROUTER_SKILL_DESC_MAX_CHARS - 1) + "…";
            }
            sb.append("- ").append(skill.getName().trim()).append(": ").append(desc).append('\n');
        }
        return sb.toString().trim();
    }
}
