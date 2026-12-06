package com.mcc.webagent.processor.ppt;

import com.mcc.webagent.agent.context.PptRunContext;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.model.po.PptDeckPO;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PptPipelineProcessorHelperTest {

    private record DummyPptProcessor(
            String name,
            int orderVal,
            String[] types,
            boolean shortCircuit,
            List<String> trace)
            implements PptPipelineProcessor {
        @Override
        public String[] type() {
            return types;
        }

        @Override
        public int order() {
            return orderVal;
        }

        @Override
        public boolean accept(PptPipelineContext context) {
            return true;
        }

        @Override
        public PptStageOutcome process(PptPipelineContext context) {
            if (trace != null) {
                trace.add(name);
            }
            return shortCircuit
                    ? PptStageOutcome.shortCircuit("stopped_by_" + name)
                    : PptStageOutcome.continued();
        }
    }

    @Test
    void throwsWhenSceneHasNoRegisteredProcessor() {
        PptDeckManager deckManager = Mockito.mock(PptDeckManager.class);
        List<PptPipelineProcessor> incomplete = List.of(
                new DummyPptProcessor("outline", PptProcessorOrder.OUTLINE_GENERATE,
                        new String[]{PptPipelineSceneEnum.OUTLINE_GENERATE.getCode()}, false, null));

        PptPipelineProcessorHelper helper = new PptPipelineProcessorHelper(incomplete, deckManager);
        PptDeckPO deck = new PptDeckPO();
        deck.setId(1L);
        PptThemeDTO theme = new PptThemeDTO();
        theme.setId("editorial");

        assertThatThrownBy(() -> helper.execute(
                PptPipelineContext.forDeckGenerate(deck, theme, null, PptRunContext.none())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未注册任何处理器");
    }

    @Test
    void executesProcessorsInDescendingOrderAndStopsOnShortCircuit() {
        PptDeckManager deckManager = Mockito.mock(PptDeckManager.class);
        List<String> trace = new ArrayList<>();
        String[] renderScenes = new String[]{
                PptPipelineSceneEnum.DECK_GENERATE.getCode(),
                PptPipelineSceneEnum.REWRITE_SLIDE_BY_AGENT.getCode(),
                PptPipelineSceneEnum.UPDATE_SLIDE_BY_CANVAS.getCode(),
                PptPipelineSceneEnum.THEME_SWITCH.getCode()
        };

        List<PptPipelineProcessor> processors = List.of(
                new DummyPptProcessor("render", PptProcessorOrder.RENDER_EXPORT, renderScenes, false, trace),
                new DummyPptProcessor("image", PptProcessorOrder.IMAGE_RESOLVE, renderScenes, false, trace),
                new DummyPptProcessor("theme", PptProcessorOrder.THEME_SWITCH,
                        new String[]{PptPipelineSceneEnum.THEME_SWITCH.getCode()}, true, trace),
                new DummyPptProcessor("canvas", PptProcessorOrder.CANVAS_SLIDE_UPDATE,
                        new String[]{PptPipelineSceneEnum.UPDATE_SLIDE_BY_CANVAS.getCode()}, false, trace),
                new DummyPptProcessor("rewrite", PptProcessorOrder.AGENT_SLIDE_REWRITE,
                        new String[]{PptPipelineSceneEnum.REWRITE_SLIDE_BY_AGENT.getCode()}, false, trace),
                new DummyPptProcessor("slides", PptProcessorOrder.SLIDES_GENERATE,
                        new String[]{PptPipelineSceneEnum.DECK_GENERATE.getCode()}, false, trace),
                new DummyPptProcessor("outline", PptProcessorOrder.OUTLINE_GENERATE,
                        new String[]{PptPipelineSceneEnum.OUTLINE_GENERATE.getCode()}, false, trace));

        PptPipelineProcessorHelper helper = new PptPipelineProcessorHelper(processors, deckManager);

        PptDeckPO deck = new PptDeckPO();
        deck.setId(1L);
        deck.setUserId(1L);
        deck.setConversationId(10L);
        PptThemeDTO theme = new PptThemeDTO();
        theme.setId("editorial");

        helper.execute(PptPipelineContext.forDeckGenerate(deck, theme, null, PptRunContext.none()));
        assertThat(trace).containsExactly("slides", "image", "render");

        trace.clear();
        helper.execute(PptPipelineContext.forThemeSwitch(deck, theme, theme, PptRunContext.none()));
        assertThat(trace).containsExactly("theme");
    }
}
