package com.mcc.webagent.processor.ppt;

import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.model.po.PptDeckPO;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.Arrays;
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
    void failsFastInConstructorWhenAnySceneHasNoRegisteredProcessor() {
        PptDeckManager deckManager = Mockito.mock(PptDeckManager.class);
        List<PptPipelineProcessor> incomplete = List.of(
                new DummyPptProcessor("outline", PptProcessorOrder.OUTLINE_GENERATE,
                        new String[]{PptPipelineSceneEnum.OUTLINE_GENERATE.getCode()}, false, null));

        assertThatThrownBy(() -> new PptPipelineProcessorHelper(incomplete, deckManager))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未注册任何处理器");
    }

    @Test
    void failsFastInConstructorWhenSameSceneContainsDuplicateOrder() {
        PptDeckManager deckManager = Mockito.mock(PptDeckManager.class);
        String[] allScenes = Arrays.stream(PptPipelineSceneEnum.values())
                .map(PptPipelineSceneEnum::getCode)
                .toArray(String[]::new);

        List<PptPipelineProcessor> conflicting = List.of(
                new DummyPptProcessor("first", 500, allScenes, false, null),
                new DummyPptProcessor("second", 500,
                        new String[]{PptPipelineSceneEnum.DECK_GENERATE.getCode()}, false, null));

        assertThatThrownBy(() -> new PptPipelineProcessorHelper(conflicting, deckManager))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DECK_GENERATE")
                .hasMessageContaining("order=500");
    }

    @Test
    void executesPreCompiledProcessorsInDescendingOrderAndStopsOnShortCircuit() {
        PptDeckManager deckManager = Mockito.mock(PptDeckManager.class);
        List<String> trace = new ArrayList<>();
        String[] renderScenes = new String[]{
                PptPipelineSceneEnum.DECK_GENERATE.getCode(),
                PptPipelineSceneEnum.REWRITE_SLIDE_BY_AGENT.getCode(),
                PptPipelineSceneEnum.UPDATE_SLIDE_BY_CANVAS.getCode(),
                PptPipelineSceneEnum.SWITCH_THEME_BY_AGENT.getCode(),
                PptPipelineSceneEnum.SWITCH_THEME_BY_CANVAS.getCode()
        };

        List<PptPipelineProcessor> processors = List.of(
                new DummyPptProcessor("render", PptProcessorOrder.RENDER_EXPORT, renderScenes, false, trace),
                new DummyPptProcessor("image", PptProcessorOrder.IMAGE_RESOLVE, renderScenes, false, trace),
                new DummyPptProcessor("theme", PptProcessorOrder.THEME_SWITCH,
                        new String[]{
                                PptPipelineSceneEnum.SWITCH_THEME_BY_AGENT.getCode(),
                                PptPipelineSceneEnum.SWITCH_THEME_BY_CANVAS.getCode()
                        }, true, trace),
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

        PptPipelineResult fullResult = helper.execute(
                PptPipelineContext.forDeckGenerate(deck, theme, null, null, null));
        assertThat(trace).containsExactly("slides", "image", "render");
        assertThat(fullResult.getExecutedStages()).hasSize(3);
        assertThat(fullResult.isShortCircuited()).isFalse();

        trace.clear();
        PptPipelineResult shortResult = helper.execute(
                PptPipelineContext.forThemeSwitch(
                        PptPipelineSceneEnum.SWITCH_THEME_BY_CANVAS, deck, theme, theme, null));
        assertThat(trace).containsExactly("theme");
        assertThat(shortResult.getExecutedStages()).hasSize(1);
        assertThat(shortResult.isShortCircuited()).isTrue();
        assertThat(shortResult.getShortCircuitReason()).isEqualTo("stopped_by_theme");
    }
}
