package com.mcc.webagent.processor.ppt;

import com.mcc.webagent.agent.event.PptEventEmitter;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.PptStageEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.strategy.ppt.export.PptxExportStrategy;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Stage 4 处理器（{@code order = 100}，后 5 场景共享）：
 * 原生 POI 渲染与回读质检、上传新版本键 {@code v{rev}.pptx}、
 * 一次性提交唯一 {@code artifact} 行与 {@code ppt_deck} 终态，并按需推送轻量 {@code ready} 帧。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
@RequiredArgsConstructor
public class PptRenderExportProcessor implements PptPipelineProcessor {

    private final PptDeckManager pptDeckManager;
    private final PptxExportStrategy pptxExportStrategy;
    private final ObjectProvider<ObjectStorageManager> storageManagerProvider;
    private final WebAgentProperties properties;

    @Override
    public String[] type() {
        return new String[]{
                PptPipelineSceneEnum.DECK_GENERATE.getCode(),
                PptPipelineSceneEnum.REWRITE_SLIDE_BY_AGENT.getCode(),
                PptPipelineSceneEnum.UPDATE_SLIDE_BY_CANVAS.getCode(),
                PptPipelineSceneEnum.SWITCH_THEME_BY_AGENT.getCode(),
                PptPipelineSceneEnum.SWITCH_THEME_BY_CANVAS.getCode()
        };
    }

    @Override
    public int order() {
        return PptProcessorOrder.RENDER_EXPORT;
    }

    @Override
    public boolean accept(PptPipelineContext context) {
        return context.getDeck() != null
                && !PptDeckStatusEnum.OUTLINE_DRAFT.matches(context.getDeck().getStatus())
                && context.getSlides() != null
                && !context.getSlides().isEmpty();
    }

    @Override
    public PptStageOutcome process(PptPipelineContext context) {
        PptDeckPO deck = context.getDeck();
        List<PptSlideDTO> slides = context.getSlides();

        if (context.getScene().isCheckpointIntermediateStages()) {
            pptDeckManager.updateStageCheckpoint(deck, PptStageEnum.RENDER);
        }

        PptxExportStrategy.RenderResult renderResult = pptxExportStrategy.renderAndVerify(
                deck.getTitle(), slides, context.getTheme(), context.getResolvedImages());
        if (!renderResult.report().isPassed()) {
            throw new IllegalStateException(
                    "PPTX 回读质检未通过：" + String.join("; ", renderResult.report().getWarnings()));
        }

        ObjectStorageManager storageManager = storageManagerProvider.getIfAvailable();
        if (storageManager == null) {
            throw BusinessException.of(ErrorCodeEnum.STORAGE_UNAVAILABLE);
        }

        int nextRev = PptDeckManager.nextRevision(deck);
        String bucket = properties.getMinio().getBucket();
        String objectKey = "ppt/" + deck.getUserId() + "/" + deck.getId() + "/v" + nextRev + ".pptx";
        byte[] bytes = renderResult.pptxBytes();
        storageManager.ensureBucket(bucket);
        storageManager.putBytes(bucket, objectKey, bytes, PptDeckManager.PPTX_CONTENT_TYPE);

        String effectiveThemeId = context.getTheme() != null ? context.getTheme().getId() : deck.getThemeId();
        pptDeckManager.commitRenderedArtifactAndDeck(
                deck, slides, effectiveThemeId, bucket, objectKey, bytes, nextRev);

        PptEventEmitter.emitReadyFrame(context.getEventMapper(), deck, slides.size());
        return PptStageOutcome.continued();
    }
}
