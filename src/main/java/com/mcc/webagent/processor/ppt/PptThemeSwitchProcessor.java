package com.mcc.webagent.processor.ppt;

import com.mcc.webagent.agent.event.PptEventEmitter;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.model.po.PptDeckPO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;

/**
 * Stage 2 处理器（{@code order = 700}，{@code SWITCH_THEME_BY_AGENT} / {@code SWITCH_THEME_BY_CANVAS} 共享）：
 * 更新 {@code ctx.theme}；若尚无已生成幻灯片页面，则仅改库（Agent 入口同时推送大纲帧）并短路；
 * 否则不提前落库，把现有 slides 交给下游配图与渲染阶段，待渲染成功后原子提交新主题。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
@RequiredArgsConstructor
public class PptThemeSwitchProcessor implements PptPipelineProcessor {

    private final PptDeckManager pptDeckManager;

    @Override
    public String[] type() {
        return new String[]{
                PptPipelineSceneEnum.SWITCH_THEME_BY_AGENT.getCode(),
                PptPipelineSceneEnum.SWITCH_THEME_BY_CANVAS.getCode()
        };
    }

    @Override
    public int order() {
        return PptProcessorOrder.THEME_SWITCH;
    }

    @Override
    public boolean accept(PptPipelineContext context) {
        return context.getDeck() != null && context.getTargetTheme() != null;
    }

    @Override
    public PptStageOutcome process(PptPipelineContext context) {
        PptDeckPO deck = context.getDeck();
        context.setTheme(context.getTargetTheme());

        if (!PptDeckManager.hasRenderedOrGeneratedSlides(deck)) {
            pptDeckManager.saveThemeOnly(deck, context.getTheme().getId());
            PptEventEmitter.emitOutlineFrame(context.getEventMapper(), deck);
            return PptStageOutcome.shortCircuit("outline_only_theme_switched");
        }

        context.setSlides(new ArrayList<>(deck.getSlidesJson()));
        return PptStageOutcome.continued();
    }
}
