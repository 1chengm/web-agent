package com.mcc.webagent.strategy.ppt.block;

import com.mcc.webagent.common.util.PptLayoutUtils;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PptBlockRenderExecutorTest {

    @Test
    void dispatchesKnownTypesAliasesAndFallsBackToTextForUnknownType() {
        PptBlockRenderStrategy textStrategy = Mockito.mock(PptBlockRenderStrategy.class);
        when(textStrategy.supportedTypes()).thenReturn(Set.of("text"));

        PptBlockRenderStrategy calloutStrategy = Mockito.mock(PptBlockRenderStrategy.class);
        when(calloutStrategy.supportedTypes()).thenReturn(Set.of("callout", "quote"));

        PptBlockRenderExecutor executor = new PptBlockRenderExecutor(List.of(textStrategy, calloutStrategy));

        PptBlockRenderContext quoteCtx = sampleContext("QUOTE");
        executor.render(quoteCtx);
        verify(calloutStrategy).render(quoteCtx);

        PptBlockRenderContext unknownCtx = sampleContext("custom_future_block");
        executor.render(unknownCtx);
        verify(textStrategy).render(unknownCtx);
    }

    @Test
    void failsFastOnDuplicateBlockTypeOrMissingTextFallback() {
        PptBlockRenderStrategy s1 = Mockito.mock(PptBlockRenderStrategy.class);
        when(s1.supportedTypes()).thenReturn(Set.of("text", "kpi"));
        PptBlockRenderStrategy s2 = Mockito.mock(PptBlockRenderStrategy.class);
        when(s2.supportedTypes()).thenReturn(Set.of("KPI"));

        assertThatThrownBy(() -> new PptBlockRenderExecutor(List.of(s1, s2)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("kpi");

        PptBlockRenderStrategy noText = Mockito.mock(PptBlockRenderStrategy.class);
        when(noText.supportedTypes()).thenReturn(Set.of("kpi"));
        assertThatThrownBy(() -> new PptBlockRenderExecutor(List.of(noText)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("text");
    }

    private static PptBlockRenderContext sampleContext(String type) {
        PptBlockDTO block = new PptBlockDTO();
        block.setId("b1");
        block.setType(type);
        return new PptBlockRenderContext(
                null,
                null,
                new PptSlideDTO(),
                block,
                new PptLayoutUtils.RectPt(0, 0, 200, 100),
                new PptThemeDTO(),
                Map.of());
    }
}
