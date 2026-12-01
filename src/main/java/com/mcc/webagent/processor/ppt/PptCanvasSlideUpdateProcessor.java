package com.mcc.webagent.processor.ppt;

import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import com.mcc.webagent.common.util.PptJsonUtils;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.po.PptDeckPO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Stage 2 处理器（{@code order = 700}，仅 {@code UPDATE_SLIDE_BY_CANVAS}）：
 * 对画布提交的单页做规范化；若当前 Deck 仍处于 {@code OUTLINE_DRAFT} 则仅更新数据库与 revision 后短路，
 * 否则将更新后的页面列表写入上下文，交由下游配图与渲染阶段原子提交。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
@RequiredArgsConstructor
public class PptCanvasSlideUpdateProcessor implements PptPipelineProcessor {

    private final PptDeckManager pptDeckManager;

    @Override
    public String[] type() {
        return new String[]{PptPipelineSceneEnum.UPDATE_SLIDE_BY_CANVAS.getCode()};
    }

    @Override
    public int order() {
        return PptProcessorOrder.CANVAS_SLIDE_UPDATE;
    }

    @Override
    public boolean accept(PptPipelineContext context) {
        return context.getDeck() != null
                && context.getIncomingSlide() != null
                && context.getTargetPageIndex() != null
                && context.getTargetPageIndex() > 0;
    }

    @Override
    public PptStageOutcome process(PptPipelineContext context) {
        PptDeckPO deck = context.getDeck();
        List<PptSlideDTO> slides = deck.getSlidesJson() != null
                ? new ArrayList<>(deck.getSlidesJson())
                : new ArrayList<>();
        int targetPage = context.getTargetPageIndex();
        int idx = PptDeckManager.findSlideListIndex(slides, targetPage);

        PptSlideDTO normalized = PptJsonUtils.normalizeSlide(context.getIncomingSlide(), targetPage);
        normalized.setStatus(PptSlideStatusEnum.READY.getCode());
        slides.set(idx, normalized);
        context.setSlides(slides);

        if (PptDeckStatusEnum.OUTLINE_DRAFT.matches(deck.getStatus())) {
            pptDeckManager.saveDraftSlidesOnly(deck, slides);
            return PptStageOutcome.shortCircuit("outline_draft_slides_only");
        }
        return PptStageOutcome.continued();
    }
}
