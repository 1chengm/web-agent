package com.mcc.webagent.processor.ppt;

import com.mcc.webagent.agent.event.PptEventEmitter;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.po.PptDeckPO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Stage 2 处理器（{@code order = 700}，仅 {@code REWRITE_SLIDE_BY_AGENT}）：
 * 调用 {@link PptLlmClient} 重写指定页（含自纠与过期配图 URL 清理），写入内存 {@code ctx.slides} 并推送单页预览帧；
 * 不中途改库，交由 {@link PptRenderExportProcessor} 一次性提交以确保失败零污染。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
@RequiredArgsConstructor
public class PptAgentSlideRewriteProcessor implements PptPipelineProcessor {

    private final PptLlmClient pptLlmClient;

    @Override
    public String[] type() {
        return new String[]{PptPipelineSceneEnum.REWRITE_SLIDE_BY_AGENT.getCode()};
    }

    @Override
    public int order() {
        return PptProcessorOrder.AGENT_SLIDE_REWRITE;
    }

    @Override
    public boolean accept(PptPipelineContext context) {
        return context.getDeck() != null
                && context.getTargetPageIndex() != null
                && context.getTargetPageIndex() > 0;
    }

    @Override
    public PptStageOutcome process(PptPipelineContext context) {
        PptDeckPO deck = context.getDeck();
        List<PptSlideDTO> slides = deck.getSlidesJson() != null
                ? new ArrayList<>(deck.getSlidesJson())
                : new ArrayList<>();
        int pageIndex = context.getTargetPageIndex();
        int targetIdx = PptDeckManager.findSlideListIndex(slides, pageIndex);
        PptSlideDTO existingSlide = slides.get(targetIdx);
        PptOutlineDTO.SlideOutlineItem outlineItem = PptDeckManager.findOutlineItem(deck.getOutlineJson(), pageIndex);

        PptSlideDTO updatedSlide = pptLlmClient.rewriteSingleSlideWithRepair(
                deck, existingSlide, outlineItem, context.getTheme(),
                context.getInstruction(), context.getEventMapper(), context.getResolvedModel());
        slides.set(targetIdx, updatedSlide);
        context.setSlides(slides);

        PptEventEmitter.emitSlideReadyFrame(
                context.getEventMapper(), deck,
                context.getTheme() != null ? context.getTheme().getId() : deck.getThemeId(),
                updatedSlide, PptDeckManager.countCompletedSlides(slides), slides.size());
        return PptStageOutcome.continued();
    }
}
