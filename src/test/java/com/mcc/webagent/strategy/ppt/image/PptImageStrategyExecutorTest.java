package com.mcc.webagent.strategy.ppt.image;

import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.PptThemeDTO;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PptImageStrategyExecutorTest {

    @Test
    void routesByConfiguredProviderAndReturnsEmptyWhenDisabledOrPlaceholder() {
        PptImageStrategy.ImageAsset fakeAsset =
                new PptImageStrategy.ImageAsset(new byte[]{1, 2, 3}, "image/png", "demo");

        PptImageStrategy qwenMock = Mockito.mock(PptImageStrategy.class);
        when(qwenMock.getCode()).thenReturn(QwenImageStrategy.CODE);
        when(qwenMock.generate(any(), any(), anyDouble(), anyDouble())).thenReturn(Optional.of(fakeAsset));

        WebAgentProperties props = new WebAgentProperties();
        props.getPpt().getImage().setEnabled(true);
        props.getPpt().getImage().setProvider("qwen");

        PptImageStrategyExecutor executor = new PptImageStrategyExecutor(List.of(qwenMock), props);
        PptImageStrategy.ImagePromptContext ctx =
                new PptImageStrategy.ImagePromptContext("标题", "页标题", List.of(), "图注", "画面");
        PptThemeDTO theme = new PptThemeDTO();

        assertThat(executor.resolve(ctx, theme, 420, 260)).contains(fakeAsset);
        verify(qwenMock, times(1)).generate(ctx, theme, 420, 260);

        // 配置为 placeholder 时直接返回空（原生矢量占位），不调 qwen
        props.getPpt().getImage().setProvider(PptImageStrategyExecutor.PLACEHOLDER_PROVIDER_CODE);
        assertThat(executor.resolve(ctx, theme, 420, 260)).isEmpty();
        assertThat(executor.execute(PptImageStrategyExecutor.PLACEHOLDER_PROVIDER_CODE, ctx, theme, 420, 260))
                .isEmpty();

        // 关闭开关时同样直接返回空，不调 qwen
        props.getPpt().getImage().setProvider("qwen");
        props.getPpt().getImage().setEnabled(false);
        assertThat(executor.resolve(ctx, theme, 420, 260)).isEmpty();
        verify(qwenMock, times(1)).generate(ctx, theme, 420, 260);

        // 显式按未知编码调用抛出 IllegalArgumentException
        assertThatThrownBy(() -> executor.execute("unknown", ctx, theme, 420, 260))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unknown");
    }

    @Test
    void failsFastOnDuplicateOrBlankStrategyCode() {
        PptImageStrategy s1 = Mockito.mock(PptImageStrategy.class);
        when(s1.getCode()).thenReturn("qwen");
        PptImageStrategy s2 = Mockito.mock(PptImageStrategy.class);
        when(s2.getCode()).thenReturn("QWEN");

        WebAgentProperties props = new WebAgentProperties();
        assertThatThrownBy(() -> new PptImageStrategyExecutor(List.of(s1, s2), props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("qwen");

        PptImageStrategy blank = Mockito.mock(PptImageStrategy.class);
        when(blank.getCode()).thenReturn("   ");
        assertThatThrownBy(() -> new PptImageStrategyExecutor(List.of(blank), props))
                .isInstanceOf(IllegalStateException.class);
        verify(s1, never()).generate(any(), any(), anyDouble(), anyDouble());
    }
}
