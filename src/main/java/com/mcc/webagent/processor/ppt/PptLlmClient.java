package com.mcc.webagent.processor.ppt;

import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import com.mcc.webagent.common.util.JsonUtils;
import com.mcc.webagent.common.util.PptJsonUtils;
import com.mcc.webagent.common.util.PptLayoutUtils;
import com.mcc.webagent.common.util.PptPromptUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.model.po.PptDeckPO;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * PPT 结构化 LLM 调用客户端：封装 {@link ModelFactory} 流式聚合、Token 记账及单页生成/改写溢出自纠与降级。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PptLlmClient {


    private final ModelFactory modelFactory;
    private final WebAgentProperties properties;

    /**
     * 通过 AgentScope {@link Model#stream} 流式聚合结构化 JSON 输出，并线程安全累加 {@link ChatUsage}。
     */
    public String invokeStructuredModel(
            ModelSlotEnum preferredSlot,
            String systemPrompt,
            String userPrompt,
            AgentEventMapper eventMapper) {
        return invokeStructuredModel(preferredSlot, null, systemPrompt, userPrompt, eventMapper);
    }

    /**
     * 通过 AgentScope {@link Model#stream} 流式聚合结构化 JSON 输出，支持透传当轮自定义 {@code overrideModel}。
     */
    public String invokeStructuredModel(
            ModelSlotEnum preferredSlot,
            ModelFactory.ResolvedModel overrideModel,
            String systemPrompt,
            String userPrompt,
            AgentEventMapper eventMapper) {

        ModelFactory.ResolvedModel resolved = (overrideModel != null && overrideModel.getModel() != null)
                ? overrideModel
                : modelFactory.resolve(preferredSlot);
        Model model = resolved.getModel();

        List<Msg> messages = List.of(
                Msg.builder().role(MsgRole.SYSTEM).textContent(systemPrompt).build(),
                Msg.builder().role(MsgRole.USER).textContent(userPrompt).build());
        GenerateOptions options = GenerateOptions.builder()
                .temperature(0.4)
                .build();

        long startNs = System.nanoTime();
        long[] firstTokenNs = {-1L};
        int[] contentDeltaCount = {0};
        StringBuilder sb = new StringBuilder(1024);
        AtomicReference<ChatUsage> latestUsage = new AtomicReference<>();

        model.stream(messages, Collections.emptyList(), options)
                .doOnNext(resp -> {
                    if (resp == null) {
                        return;
                    }
                    boolean hasTextDelta = false;
                    if (resp.getContent() != null) {
                        for (ContentBlock cb : resp.getContent()) {
                            if (cb instanceof TextBlock tb && tb.getText() != null && !tb.getText().isEmpty()) {
                                sb.append(tb.getText());
                                hasTextDelta = true;
                            }
                        }
                    }
                    if (hasTextDelta) {
                        if (firstTokenNs[0] < 0L) {
                            firstTokenNs[0] = System.nanoTime();
                        }
                        contentDeltaCount[0]++;
                    }
                    if (resp.getUsage() != null) {
                        latestUsage.set(resp.getUsage());
                    }
                })
                .blockLast();

        long endNs = System.nanoTime();
        ChatUsage usage = latestUsage.get();
        if (eventMapper != null && usage != null) {
            long ttftMs = firstTokenNs[0] > 0L ? Math.max(0L, (firstTokenNs[0] - startNs) / 1_000_000L) : -1L;
            long decodeMs = firstTokenNs[0] > 0L ? Math.max(0L, (endNs - firstTokenNs[0]) / 1_000_000L) : 0L;
            eventMapper.getTelemetry().recordAuxiliaryCall(usage, ttftMs, decodeMs, contentDeltaCount[0]);
            eventMapper.emitUsageSnapshot();
        }
        return sb.toString();
    }

    /**
     * 单页生成 + 溢出自纠循环 + {@code FALLBACK} 安全降级；中途检测到 {@code stopRequested} 时返回 {@code null}。
     */
    public PptSlideDTO generateSingleSlideWithRepair(
            PptDeckPO deck,
            PptOutlineDTO.SlideOutlineItem item,
            PptThemeDTO theme,
            String instruction,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested) {
        return generateSingleSlideWithRepair(deck, item, theme, instruction, eventMapper, stopRequested, null);
    }

    public PptSlideDTO generateSingleSlideWithRepair(
            PptDeckPO deck,
            PptOutlineDTO.SlideOutlineItem item,
            PptThemeDTO theme,
            String instruction,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested,
            ModelFactory.ResolvedModel overrideModel) {

        int maxRepairs = Math.max(0, properties.getPpt().getMaxSlideRepairAttempts());
        String sysPrompt = PptPromptUtils.buildSlideSystemPrompt();
        String userPrompt = PptPromptUtils.buildSlideUserPrompt(deck, item, theme, instruction);

        String lastRaw = null;
        List<String> lastIssues = Collections.emptyList();

        for (int attempt = 0; attempt <= maxRepairs; attempt++) {
            if (stopRequested != null && stopRequested.get()) {
                return null;
            }
            try {
                String prompt = attempt == 0
                        ? userPrompt
                        : PptPromptUtils.buildSlideRepairPrompt(item, lastRaw, lastIssues);
                lastRaw = invokeStructuredModel(ModelSlotEnum.PPT, overrideModel, sysPrompt, prompt, eventMapper);
                PptSlideDTO slide = PptJsonUtils.parseAndNormalizeSlide(lastRaw, item.getPageIndex());
                lastIssues = PptLayoutUtils.checkOverflow(slide);
                if (lastIssues.isEmpty()) {
                    slide.setStatus(PptSlideStatusEnum.READY.getCode());
                    return slide;
                }
            } catch (Exception e) {
                lastIssues = List.of("JSON 解析失败：" + e.getMessage());
            }
        }

        log.warn("第 {} 页经 {} 轮自纠仍未通过质检，自动降级为 FALLBACK 安全版式：{}",
                item.getPageIndex(), maxRepairs, lastIssues);
        return PptJsonUtils.buildFallbackSlide(item.getPageIndex(), item.getTitle(), item.getKeyPoints());
    }

    /**
     * 对话式单页改写 + 溢出自纠 + 过期图片 URL 清理 + {@code FALLBACK} 安全降级。
     */
    public PptSlideDTO rewriteSingleSlideWithRepair(
            PptDeckPO deck,
            PptSlideDTO existingSlide,
            PptOutlineDTO.SlideOutlineItem outlineItem,
            PptThemeDTO theme,
            String instruction,
            AgentEventMapper eventMapper) {
        return rewriteSingleSlideWithRepair(deck, existingSlide, outlineItem, theme, instruction, eventMapper, null);
    }

    public PptSlideDTO rewriteSingleSlideWithRepair(
            PptDeckPO deck,
            PptSlideDTO existingSlide,
            PptOutlineDTO.SlideOutlineItem outlineItem,
            PptThemeDTO theme,
            String instruction,
            AgentEventMapper eventMapper,
            ModelFactory.ResolvedModel overrideModel) {

        int maxRepairs = Math.max(0, properties.getPpt().getMaxSlideRepairAttempts());
        String sysPrompt = PptPromptUtils.buildSlideSystemPrompt();
        String existingJson = JsonUtils.toJsonOrFallback(existingSlide, "{}");
        String basePrompt = PptPromptUtils.buildSlideRewriteUserPrompt(
                deck, existingSlide, existingJson, outlineItem, theme, instruction);

        String lastRaw = null;
        List<String> lastIssues = Collections.emptyList();
        for (int attempt = 0; attempt <= maxRepairs; attempt++) {
            try {
                String prompt = attempt == 0
                        ? basePrompt
                        : PptPromptUtils.buildSlideRepairPrompt(outlineItem, lastRaw, lastIssues);
                lastRaw = invokeStructuredModel(ModelSlotEnum.PPT, overrideModel, sysPrompt, prompt, eventMapper);
                PptSlideDTO slide = PptJsonUtils.parseAndNormalizeSlide(lastRaw, existingSlide.getPageIndex());
                lastIssues = PptLayoutUtils.checkOverflow(slide);
                if (lastIssues.isEmpty()) {
                    clearStaleImageUrlsOnEdit(existingSlide, slide, instruction);
                    slide.setStatus(PptSlideStatusEnum.READY.getCode());
                    return slide;
                }
            } catch (Exception e) {
                lastIssues = List.of("JSON 解析失败：" + e.getMessage());
            }
        }
        List<String> fallbackPoints = outlineItem != null ? outlineItem.getKeyPoints() : List.of();
        return PptJsonUtils.buildFallbackSlide(existingSlide.getPageIndex(), existingSlide.getTitle(), fallbackPoints);
    }

    /**
     * 单页改稿后清理过期的 {@code imageUrl} 缓存：若图片块的 {@code imagePrompt}/{@code imageCaption} 发生变化，
     * 或用户指令明确要求重画/更换/补充配图，则置空旧 URL，触发配图处理器重新调用生图模型。
     */
    static void clearStaleImageUrlsOnEdit(PptSlideDTO before, PptSlideDTO after, String instruction) {
        if (after == null || after.getBlocks() == null || after.getBlocks().isEmpty()) {
            return;
        }
        Map<String, PptBlockDTO> prevImages = new LinkedHashMap<>();
        if (before != null && before.getBlocks() != null) {
            for (PptBlockDTO b : before.getBlocks()) {
                if (b != null && b.getId() != null && "image".equalsIgnoreCase(b.getType())) {
                    prevImages.put(b.getId(), b);
                }
            }
        }
        String lowerInstr = instruction != null ? instruction.toLowerCase(Locale.ROOT) : "";
        boolean explicitImageRefresh = lowerInstr.contains("图")
                || lowerInstr.contains("配图")
                || lowerInstr.contains("插图")
                || lowerInstr.contains("视觉")
                || lowerInstr.contains("重画")
                || lowerInstr.contains("重新生成")
                || lowerInstr.contains("image");

        for (PptBlockDTO block : after.getBlocks()) {
            if (block == null || !"image".equalsIgnoreCase(block.getType())) {
                continue;
            }
            PptBlockDTO prev = block.getId() != null ? prevImages.get(block.getId()) : null;
            boolean promptChanged = prev == null
                    || !Objects.equals(safeTrim(prev.getImagePrompt()), safeTrim(block.getImagePrompt()))
                    || !Objects.equals(safeTrim(prev.getImageCaption()), safeTrim(block.getImageCaption()));
            if (explicitImageRefresh || promptChanged) {
                block.setImageUrl(null);
            }
        }
    }

    private static String safeTrim(String s) {
        return s == null ? "" : s.trim();
    }
}
