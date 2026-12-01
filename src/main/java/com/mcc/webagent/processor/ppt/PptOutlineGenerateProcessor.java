package com.mcc.webagent.processor.ppt;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.event.PptEventEmitter;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.util.PptJsonUtils;
import com.mcc.webagent.common.util.PptPromptUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.DocumentIngestManager;
import com.mcc.webagent.manager.PptCatalogManager;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSourceSectionDTO;
import com.mcc.webagent.model.po.PptDeckPO;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;

/**
 * Stage 1 处理器（{@code order = 800}）：参考文档摄取、调用结构化 PPT 模型生成大纲、
 * Upsert {@code ppt_deck} 与稳定 {@code artifact} 并推送 {@code outline} 帧。
 * <p>注：大纲生成不做半途暂停短路。</p>
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
@RequiredArgsConstructor
public class PptOutlineGenerateProcessor implements PptPipelineProcessor {

    private static final int DEFAULT_SLIDE_COUNT = 8;
    private static final int MIN_SLIDE_COUNT = 3;

    private final DocumentIngestManager documentIngestManager;
    private final PptCatalogManager catalogManager;
    private final PptDeckManager pptDeckManager;
    private final PptLlmClient pptLlmClient;
    private final WebAgentProperties properties;
    @Qualifier("jackson2ObjectMapper")
    private final ObjectMapper jackson2;

    @Override
    public String[] type() {
        return new String[]{PptPipelineSceneEnum.OUTLINE_GENERATE.getCode()};
    }

    @Override
    public int order() {
        return PptProcessorOrder.OUTLINE_GENERATE;
    }

    @Override
    public boolean accept(PptPipelineContext context) {
        return context.getTopic() != null && !context.getTopic().isBlank() && context.getTheme() != null;
    }

    @Override
    public PptStageOutcome process(PptPipelineContext context) {
        int maxSlides = properties.getPpt().getMaxSlides();
        Integer requestedSlides = context.getSlideCount();
        int targetSlides = (requestedSlides != null && requestedSlides >= MIN_SLIDE_COUNT)
                ? Math.min(requestedSlides, maxSlides)
                : Math.min(DEFAULT_SLIDE_COUNT, maxSlides);

        List<PptSourceSectionDTO> sections = Collections.emptyList();
        if (context.getAttachmentIds() != null && !context.getAttachmentIds().isEmpty()) {
            sections = documentIngestManager.ingestAttachments(
                    context.getUserId(), context.getConversationId(), context.getAttachmentIds());
        }

        String sysPrompt = PptPromptUtils.buildOutlineSystemPrompt();
        String userPrompt = PptPromptUtils.buildOutlineUserPrompt(
                context.getTopic(),
                targetSlides,
                context.getTheme(),
                catalogManager.buildPresetSummaryForPrompt(),
                sections);

        String rawJson = pptLlmClient.invokeStructuredModel(
                ModelSlotEnum.PPT, sysPrompt, userPrompt, context.getEventMapper());
        PptOutlineDTO outline = PptJsonUtils.parseAndNormalizeOutline(
                jackson2, rawJson, context.getTopic().trim(), maxSlides);

        PptDeckPO persisted = pptDeckManager.upsertOutlineDeck(
                context.getUserId(),
                context.getConversationId(),
                context.getTurnId(),
                context.getDeck(),
                outline,
                context.getTheme().getId(),
                sections);
        context.setDeck(persisted);

        PptEventEmitter.emitOutlineFrame(context.getEventMapper(), persisted);
        return PptStageOutcome.continued();
    }
}
