package com.mcc.webagent.channel.router;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.channel.util.ChannelContextFormatter;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelIntentActionEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.param.ChannelIntentRouteParam;
import com.mcc.webagent.model.po.ChannelTaskPO;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * IM 渠道 Slow Path 轻量 SuperAgent 意图路由器：
 * <ol>
 *   <li>仅面向已绑定用户的自然语言消息触发，使用非思考轻量模型槽位（{@code router -> memory -> chat}），
 *       显式关闭 {@code enable_thinking} 与 {@code enable_search}、设置 {@code temperature=0.0}；</li>
 *   <li>遵循「Model Proposes, Code Decides」原则：模型仅输出紧凑 JSON 建议，
 *       所有 {@code targetTaskSeq}、任务模式匹配、低置信度降级与歧义候选均由程序执行确定性硬校验；</li>
 *   <li>任何超时、网络异常或非法 JSON 输出一律安全降级为 {@link ChannelIntentDecision#directChat()}，绝不阻塞主流程。</li>
 * </ol>
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Component
@RequiredArgsConstructor
public class ChannelIntentRouter {

    private static final Logger logger = LoggerFactory.getLogger(ChannelIntentRouter.class);

    private static final int ROUTER_MAX_TOKENS = 256;
    private static final int MIN_TIMEOUT_SECONDS = 1;
    private static final int ROUTER_TRUNK_SUMMARY_MAX_CHARS = 1200;
    private static final String CONFIDENCE_LOW = "low";
    private static final String CONFIDENCE_MEDIUM = "medium";

    private static final List<String> PPT_HINTS = List.of(
            "ppt", "幻灯片", "演示文稿", "大纲", "封面", "第", "页", "课件");
    private static final List<String> WEB_HINTS = List.of(
            "网页", "网站", "页面", "官网", "站点", "web", "按钮", "前端", "报名页", "主页", "发布");

    private static final String SYSTEM_PROMPT = """
            你是 Epsilon IM 聊天窗口的轻量意图路由器（SuperAgent Router）。请结合「近期任务账本」「主干近期对话」与「用户最新消息」，判断最合适的执行动作。
            必须严格遵守以下 6 条铁律：
            1. 只输出严格单行 JSON，禁止输出 Markdown 代码块、解释或任何多余文字。JSON 结构为：
               {"action":"DIRECT_CHAT|START_PPT|START_WEB_APP|CONTINUE_TASK|PUBLISH_WEB_APP|CLARIFY","targetTaskSeq":null,"confidence":"high|medium|low","clarifyCandidates":[],"clarifyQuestion":null}
            2. 只有当用户明确表达要生成/制作 PPT 或网页应用，或明确指代某条已有任务进行修改/确认/换主题/发布时，才选择非 DIRECT_CHAT 动作；日常问答、头脑风暴、讨论方案、总结前文一律选 DIRECT_CHAT。
            3. 绝对禁止把新主题塞进旧任务：当用户提出全新主题，或出现「再做一个 / 再帮我做一份 / 新建一个 / 帮我做一份 XXX」时，必须输出 START_PPT 或 START_WEB_APP，且 targetTaskSeq 必须为 null。
            4. 仅当用户明确指代某已有任务（提及标题关键词、任务编号 #N，或紧接唯一待确认/刚完成任务发出修改、确认、换主题、发布指令）时，才输出 CONTINUE_TASK 或 PUBLISH_WEB_APP 并填写对应整数 targetTaskSeq。
            5. 存在多个同类型候选任务且用户指代含糊（例如账本中同时有咖啡 PPT 与四六级 PPT，用户只说「把刚才那份 PPT 换个主题」）时，必须输出 CLARIFY，在 clarifyCandidates 中列出候选整数编号数组，并在 clarifyQuestion 中给出一句简短反问。
            6. 绝不重写实现计划，不生成多余文本。""";

    private final ModelFactory modelFactory;
    private final WebAgentProperties properties;
    @Qualifier("jackson2ObjectMapper")
    private final ObjectMapper jackson2;

    /**
     * 对已绑定用户的自然语言消息执行轻量意图分类与程序硬校验。
     *
     * @param param 路由上下文参数
     * @return 经过确定性校验的不可变意图决策
     */
    public ChannelIntentDecision route(ChannelIntentRouteParam param) {
        if (param == null || param.getUserText() == null || param.getUserText().isBlank()) {
            return ChannelIntentDecision.directChat();
        }
        WebAgentProperties.Channel.Router routerCfg = properties.getChannel().getRouter();
        if (routerCfg == null || !routerCfg.isEnabled()) {
            return ChannelIntentDecision.directChat();
        }

        String slotName = resolveRouterSlot(routerCfg);
        if (slotName == null) {
            logger.warn("未找到可用 IM Router 模型槽位，保守降级 DIRECT_CHAT");
            return ChannelIntentDecision.directChat();
        }

        int timeoutSeconds = Math.max(MIN_TIMEOUT_SECONDS, routerCfg.getTimeoutSeconds());
        String userPrompt = buildUserPrompt(param);

        String rawOutput;
        try {
            Model model = modelFactory.getModel(slotName);
            List<Msg> messages = List.of(
                    Msg.builder().role(MsgRole.SYSTEM).textContent(SYSTEM_PROMPT).build(),
                    Msg.builder().role(MsgRole.USER).textContent(userPrompt).build());
            GenerateOptions options = GenerateOptions.builder()
                    .temperature(0.0)
                    .maxTokens(ROUTER_MAX_TOKENS)
                    .additionalBodyParam("enable_thinking", Boolean.FALSE)
                    .additionalBodyParam("enable_search", Boolean.FALSE)
                    .build();

            StringBuilder sb = new StringBuilder(256);
            model.stream(messages, Collections.emptyList(), options)
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .doOnNext(resp -> {
                        if (resp == null || resp.getContent() == null) {
                            return;
                        }
                        for (ContentBlock cb : resp.getContent()) {
                            if (cb instanceof TextBlock tb && tb.getText() != null) {
                                sb.append(tb.getText());
                            }
                        }
                    })
                    .blockLast(Duration.ofSeconds(timeoutSeconds + 1L));
            rawOutput = sb.toString();
        } catch (Exception e) {
            logger.warn("IM Slow Path Router 模型调用异常或超时（已安全降级 DIRECT_CHAT）：slot={}, error={}",
                    slotName, e.getMessage());
            return ChannelIntentDecision.directChat();
        }

        return parseAndGuard(rawOutput, param);
    }

    private String resolveRouterSlot(WebAgentProperties.Channel.Router routerCfg) {
        String configured = routerCfg.getModelSlot();
        if (configured != null && !configured.isBlank()) {
            String trimmed = configured.trim();
            if (modelFactory.hasSlot(trimmed)) {
                return trimmed;
            }
        }
        String memorySlot = ModelSlotEnum.MEMORY.getCode();
        if (modelFactory.hasSlot(memorySlot)) {
            return memorySlot;
        }
        String chatSlot = ModelSlotEnum.CHAT.getCode();
        if (modelFactory.hasSlot(chatSlot)) {
            return chatSlot;
        }
        return null;
    }

    private String buildUserPrompt(ChannelIntentRouteParam param) {
        String scopeLabel = param.getChatScope() == ChannelChatScopeEnum.GROUP ? "GROUP（群聊）" : "DM（私聊）";
        String ledger = ChannelContextFormatter.formatTaskLedgerForRouter(param.getRecentTasks());
        String trunkSummary = ChannelContextFormatter.formatRecentTrunkMessagesForRouter(
                param.getRecentTrunkMessages(), ROUTER_TRUNK_SUMMARY_MAX_CHARS);

        StringBuilder sb = new StringBuilder(512);
        sb.append("聊天场景：").append(scopeLabel).append('\n');
        sb.append("近期任务账本：\n");
        sb.append(ledger.isEmpty() ? "（无活跃任务）" : ledger).append('\n');
        sb.append("主干近期对话：\n");
        sb.append(trunkSummary.isEmpty() ? "（无近期对话）" : trunkSummary).append('\n');
        sb.append("用户最新消息：\n").append(param.getUserText().trim());
        return sb.toString();
    }

    private ChannelIntentDecision parseAndGuard(String rawOutput, ChannelIntentRouteParam param) {
        String jsonText = extractJsonPayload(rawOutput);
        if (jsonText == null) {
            logger.warn("IM Slow Path Router 返回非 JSON 文本，保守降级 DIRECT_CHAT");
            return ChannelIntentDecision.directChat();
        }

        JsonNode root;
        try {
            root = jackson2.readTree(jsonText);
        } catch (Exception e) {
            logger.warn("IM Slow Path Router JSON 解析失败（保守降级 DIRECT_CHAT）：{}", e.getMessage());
            return ChannelIntentDecision.directChat();
        }
        if (root == null || !root.isObject()) {
            return ChannelIntentDecision.directChat();
        }

        ChannelIntentActionEnum action = ChannelIntentActionEnum
                .fromCode(root.path("action").asText(null))
                .orElse(ChannelIntentActionEnum.DIRECT_CHAT);
        Integer targetTaskSeq = parsePositiveIntNode(root.get("targetTaskSeq"));
        String confidence = normalizeConfidence(root.path("confidence").asText(CONFIDENCE_MEDIUM));
        List<Integer> rawCandidates = parseCandidateSeqs(root);
        String clarifyQuestion = normalizeNullableText(root.path("clarifyQuestion").asText(null));

        Map<Integer, ChannelTaskPO> tasksBySeq = indexActiveTasks(param.getRecentTasks());
        return applyGuardrails(action, targetTaskSeq, confidence, rawCandidates, clarifyQuestion, param.getUserText(), tasksBySeq);
    }

    private ChannelIntentDecision applyGuardrails(
            ChannelIntentActionEnum action,
            Integer targetTaskSeq,
            String confidence,
            List<Integer> rawCandidates,
            String clarifyQuestion,
            String userText,
            Map<Integer, ChannelTaskPO> tasksBySeq) {

        return switch (action) {
            case DIRECT_CHAT -> new ChannelIntentDecision(
                    ChannelIntentActionEnum.DIRECT_CHAT, null, confidence, Collections.emptyList(), null);

            case START_PPT, START_WEB_APP -> {
                if (CONFIDENCE_LOW.equals(confidence)) {
                    yield ChannelIntentDecision.directChat();
                }
                yield new ChannelIntentDecision(action, null, confidence, Collections.emptyList(), null);
            }

            case CONTINUE_TASK -> {
                if (CONFIDENCE_LOW.equals(confidence)) {
                    yield ChannelIntentDecision.directChat();
                }
                if (targetTaskSeq != null && tasksBySeq.containsKey(targetTaskSeq)) {
                    yield new ChannelIntentDecision(
                            ChannelIntentActionEnum.CONTINUE_TASK, targetTaskSeq, confidence, Collections.emptyList(), null);
                }
                // 防幻觉硬校验：编号不存在于当前窗口账本 → 若有多个同类型候选则降级 CLARIFY，否则降级 DIRECT_CHAT
                List<Integer> ambiguousCandidates = resolveAmbiguousSameModeCandidates(userText, tasksBySeq);
                if (ambiguousCandidates.size() >= 2) {
                    yield new ChannelIntentDecision(
                            ChannelIntentActionEnum.CLARIFY,
                            null,
                            confidence,
                            ambiguousCandidates,
                            "当前有多个同类任务，请问你要继续操作哪一个？");
                }
                yield ChannelIntentDecision.directChat();
            }

            case PUBLISH_WEB_APP -> {
                if (CONFIDENCE_LOW.equals(confidence)) {
                    yield ChannelIntentDecision.directChat();
                }
                if (targetTaskSeq != null) {
                    ChannelTaskPO target = tasksBySeq.get(targetTaskSeq);
                    if (target != null && AgentModeEnum.WEB_APP.matches(target.getMode())) {
                        yield new ChannelIntentDecision(
                                ChannelIntentActionEnum.PUBLISH_WEB_APP, targetTaskSeq, confidence, Collections.emptyList(), null);
                    }
                }
                List<Integer> webSeqs = listTaskSeqsByMode(tasksBySeq, AgentModeEnum.WEB_APP);
                if (targetTaskSeq == null && webSeqs.size() == 1) {
                    yield new ChannelIntentDecision(
                            ChannelIntentActionEnum.PUBLISH_WEB_APP, webSeqs.get(0), confidence, Collections.emptyList(), null);
                }
                if (webSeqs.size() >= 2) {
                    yield new ChannelIntentDecision(
                            ChannelIntentActionEnum.CLARIFY,
                            null,
                            confidence,
                            webSeqs,
                            "当前有多个网页应用任务，请问你要发布哪一个？");
                }
                yield ChannelIntentDecision.directChat();
            }

            case CLARIFY -> {
                List<Integer> validCandidates = filterValidCandidates(rawCandidates, tasksBySeq);
                if (validCandidates.size() >= 2) {
                    yield new ChannelIntentDecision(
                            ChannelIntentActionEnum.CLARIFY, null, confidence, validCandidates, clarifyQuestion);
                }
                yield ChannelIntentDecision.directChat();
            }
        };
    }

    private static List<Integer> resolveAmbiguousSameModeCandidates(
            String userText,
            Map<Integer, ChannelTaskPO> tasksBySeq) {
        List<Integer> pptSeqs = listTaskSeqsByMode(tasksBySeq, AgentModeEnum.PPT);
        List<Integer> webSeqs = listTaskSeqsByMode(tasksBySeq, AgentModeEnum.WEB_APP);

        String lower = userText != null ? userText.toLowerCase(Locale.ROOT) : "";
        boolean mentionsPpt = containsAny(lower, PPT_HINTS);
        boolean mentionsWeb = containsAny(lower, WEB_HINTS);

        if (mentionsPpt && !mentionsWeb && pptSeqs.size() >= 2) {
            return pptSeqs;
        }
        if (mentionsWeb && !mentionsPpt && webSeqs.size() >= 2) {
            return webSeqs;
        }
        if (pptSeqs.size() >= 2 && webSeqs.size() < 2) {
            return pptSeqs;
        }
        if (webSeqs.size() >= 2 && pptSeqs.size() < 2) {
            return webSeqs;
        }
        return Collections.emptyList();
    }

    private static List<Integer> listTaskSeqsByMode(Map<Integer, ChannelTaskPO> tasksBySeq, AgentModeEnum mode) {
        List<Integer> seqs = new ArrayList<>();
        for (ChannelTaskPO task : tasksBySeq.values()) {
            if (task != null && task.getTaskSeq() != null && mode.matches(task.getMode())) {
                seqs.add(task.getTaskSeq());
            }
        }
        seqs.sort(Comparator.naturalOrder());
        return seqs;
    }

    private static List<Integer> filterValidCandidates(
            List<Integer> rawCandidates,
            Map<Integer, ChannelTaskPO> tasksBySeq) {
        if (rawCandidates == null || rawCandidates.isEmpty()) {
            return Collections.emptyList();
        }
        Set<Integer> valid = new LinkedHashSet<>();
        for (Integer seq : rawCandidates) {
            if (seq != null && tasksBySeq.containsKey(seq)) {
                valid.add(seq);
            }
        }
        return new ArrayList<>(valid);
    }

    private static Map<Integer, ChannelTaskPO> indexActiveTasks(List<ChannelTaskPO> tasks) {
        if (tasks == null || tasks.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Integer, ChannelTaskPO> map = new LinkedHashMap<>();
        for (ChannelTaskPO task : tasks) {
            if (task == null || task.getTaskSeq() == null || task.getTaskSeq() <= 0) {
                continue;
            }
            if (Boolean.TRUE.equals(task.getArchived())) {
                continue;
            }
            map.putIfAbsent(task.getTaskSeq(), task);
        }
        return map;
    }

    private static String extractJsonPayload(String rawOutput) {
        if (rawOutput == null || rawOutput.isBlank()) {
            return null;
        }
        String trimmed = rawOutput.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            if (firstNewline >= 0) {
                trimmed = trimmed.substring(firstNewline + 1).trim();
            }
            if (trimmed.endsWith("```")) {
                trimmed = trimmed.substring(0, trimmed.length() - 3).trim();
            }
        }
        int start = trimmed.indexOf('{');
        int end = trimmed.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        return trimmed.substring(start, end + 1);
    }

    private static Integer parsePositiveIntNode(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isIntegralNumber()) {
            int val = node.asInt(-1);
            return val > 0 ? val : null;
        }
        if (node.isTextual()) {
            String text = node.asText("").trim();
            if (text.startsWith("#")) {
                text = text.substring(1).trim();
            }
            try {
                int val = Integer.parseInt(text);
                return val > 0 ? val : null;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static List<Integer> parseCandidateSeqs(JsonNode root) {
        JsonNode arrayNode = root.get("clarifyCandidates");
        if (arrayNode == null || !arrayNode.isArray()) {
            arrayNode = root.get("clarifyCandidateSeqs");
        }
        if (arrayNode == null || !arrayNode.isArray()) {
            return Collections.emptyList();
        }
        List<Integer> list = new ArrayList<>();
        for (JsonNode item : arrayNode) {
            Integer seq = parsePositiveIntNode(item);
            if (seq != null) {
                list.add(seq);
            }
        }
        return list;
    }

    private static String normalizeConfidence(String raw) {
        if (raw == null || raw.isBlank()) {
            return CONFIDENCE_MEDIUM;
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if ("high".equals(lower) || CONFIDENCE_MEDIUM.equals(lower) || CONFIDENCE_LOW.equals(lower)) {
            return lower;
        }
        return CONFIDENCE_MEDIUM;
    }

    private static String normalizeNullableText(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }

    private static boolean containsAny(String lowerText, List<String> keywords) {
        for (String kw : keywords) {
            if (lowerText.contains(kw)) {
                return true;
            }
        }
        return false;
    }
}
