package com.mcc.webagent.processor.ppt;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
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
public class PptLlmClient {

    private static final Logger logger = LoggerFactory.getLogger(PptLlmClient.class);

    private final ModelFactory modelFactory;
    private final WebAgentProperties properties;
    @Qualifier("jackson2ObjectMapper")
    private final ObjectMapper jackson2;

    /**
     * 通过 AgentScope {@link Model#stream} 流式聚合结构化 JSON 输出，并线程安全累加 {@link ChatUsage}。
     */
    public String invokeStructuredModel(
            ModelSlotEnum preferredSlot,
            String systemPrompt,
            String userPrompt,
            AgentEventMapper eventMapper) {

        ModelSlotEnum effectiveSlot = modelFactory.hasSlot(preferredSlot) ? preferredSlot : ModelSlotEnum.CHAT;
        Model model = modelFactory.getModel(effectiveSlot);

        List<Msg> messages = List.of(
                Msg.builder().role(MsgRole.SYSTEM).textContent(systemPrompt).build(),
                Msg.builder().role(MsgRole.USER).textContent(userPrompt).build());
        GenerateOptions options = GenerateOptions.builder()
                .temperature(0.4)
                .build();

        StringBuilder sb = new StringBuilder(1024);
        AtomicReference<ChatUsage> latestUsage = new AtomicReference<>();

        model.stream(messages, Collections.emptyList(), options)
                .doOnNext(resp -> {
                    if (resp == null) {
                        return;
                    }
                    if (resp.getContent() != null) {
                        for (ContentBlock cb : resp.getContent()) {
                            if (cb instanceof TextBlock tb && tb.getText() != null) {
                                sb.append(tb.getText());
                            }
                        }
                    }
                    if (resp.getUsage() != null) {
                        latestUsage.set(resp.getUsage());
                    }
                })
                .blockLast();

        ChatUsage usage = latestUsage.get();
        if (eventMapper != null && usage != null) {
            eventMapper.usageAccumulator().add(effectiveSlot, usage.getInputTokens(), usage.getOutputTokens());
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
                lastRaw = invokeStructuredModel(ModelSlotEnum.PPT, sysPrompt, prompt, eventMapper);
                PptSlideDTO slide = PptJsonUtils.parseAndNormalizeSlide(jackson2, lastRaw, item.getPageIndex());
                lastIssues = PptLayoutUtils.checkOverflow(slide);
                if (lastIssues.isEmpty()) {
                    slide.setStatus(PptSlideStatusEnum.READY.getCode());
                    return slide;
                }
            } catch (Exception e) {
                lastIssues = List.of("JSON 解析失败：" + e.getMessage());
            }
        }

        logger.warn("第 {} 页经 {} 轮自纠仍未通过质检，自动降级为 FALLBACK 安全版式：{}",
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

        int maxRepairs = Math.max(0, properties.getPpt().getMaxSlideRepairAttempts());
        String sysPrompt = PptPromptUtils.buildSlideSystemPrompt();
        String existingJson;
        try {
            existingJson = jackson2.writeValueAsString(existingSlide);
        } catch (Exception e) {
            existingJson = "{}";
        }
        String basePrompt = PptPromptUtils.buildSlideRewriteUserPrompt(
                deck, existingSlide, existingJson, outlineItem, theme, instruction);

        String lastRaw = null;
        List<String> lastIssues = Collections.emptyList();
        for (int attempt = 0; attempt <= maxRepairs; attempt++) {
            try {
                String prompt = attempt == 0
                        ? basePrompt
                        : PptPromptUtils.buildSlideRepairPrompt(outlineItem, lastRaw, lastIssues);
                lastRaw = invokeStructuredModel(ModelSlotEnum.PPT, sysPrompt, prompt, eventMapper);
                PptSlideDTO slide = PptJsonUtils.parseAndNormalizeSlide(jackson2, lastRaw, existingSlide.getPageIndex());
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
