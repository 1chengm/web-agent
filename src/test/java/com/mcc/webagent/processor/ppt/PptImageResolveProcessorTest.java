package com.mcc.webagent.processor.ppt;

import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptFlexNodeDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.strategy.ppt.image.PptImageStrategy;
import com.mcc.webagent.strategy.ppt.image.PptImageStrategyExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link PptImageResolveProcessor} 单元测试：验证并发配图阶段失败项在串行补偿轮次中自动补齐。
 *
 * @author web-agent
 * @since 2026-12-06
 */
class PptImageResolveProcessorTest {

    @Test
    @SuppressWarnings("unchecked")
    void serialCompensationRecoversImagesThatFailedInParallelPass() {
        PptDeckManager deckManager = mock(PptDeckManager.class);
        ObjectStorageManager storageManager = mock(ObjectStorageManager.class);
        ObjectProvider<ObjectStorageManager> storageProvider = mock(ObjectProvider.class);
        when(storageProvider.getIfAvailable()).thenReturn(storageManager);

        WebAgentProperties props = new WebAgentProperties();
        props.getPpt().getImage().setEnabled(true);
        props.getPpt().getImage().setProvider("flaky");
        props.getPpt().getImage().setConcurrency(2);
        props.getPpt().getImage().setStaggerDelayMs(0L);
        props.getPpt().getImage().setSerialCompensationEnabled(true);

        Map<String, AtomicInteger> attemptsByPrompt = new ConcurrentHashMap<>();
        PptImageStrategy flakyStrategy = new PptImageStrategy() {
            @Override
            public String getCode() {
                return "flaky";
            }

            @Override
            public Optional<ImageAsset> generate(ImagePromptContext ctx, PptThemeDTO theme, double widthPt, double heightPt) {
                int attempt = attemptsByPrompt
                        .computeIfAbsent(ctx.imagePrompt(), k -> new AtomicInteger(0))
                        .incrementAndGet();
                // 模拟首轮并发中仅第 1 张成功，第 2、3 张首轮失败、串行补偿轮次恢复
                if ("prompt-1".equals(ctx.imagePrompt()) || attempt >= 2) {
                    return Optional.of(new ImageAsset(new byte[]{1, 2, 3, 4}, "image/png", ctx.imageCaption()));
                }
                return Optional.empty();
            }
        };

        PptImageStrategyExecutor executor = new PptImageStrategyExecutor(List.of(flakyStrategy), props);
        PptImageResolveProcessor processor = new PptImageResolveProcessor(deckManager, executor, storageProvider, props);

        PptDeckPO deck = new PptDeckPO();
        deck.setId(42L);
        deck.setUserId(7L);
        deck.setTitle("并发补偿测试");
        deck.setThemeId("editorial");
        deck.setStatus(PptDeckStatusEnum.RUNNING.getCode());

        List<PptSlideDTO> slides = List.of(
                slideWithImage(1, "img1", "图1", "prompt-1"),
                slideWithImage(2, "img2", "图2", "prompt-2"),
                slideWithImage(3, "img3", "图3", "prompt-3"));

        PptPipelineContext ctx = PptPipelineContext.forDeckGenerate(
                deck, null, null, null, new AtomicBoolean(false));
        ctx.setSlides(slides);

        PptStageOutcome outcome = processor.process(ctx);

        assertThat(outcome.isShortCircuit()).isFalse();
        assertThat(ctx.getResolvedImages()).containsOnlyKeys("1:img1", "2:img2", "3:img3");
        assertThat(slides.get(0).getBlocks().get(0).getImageUrl()).startsWith("/api/files/view/ppt/7/42/images/p1-img1-");
        assertThat(slides.get(1).getBlocks().get(0).getImageUrl()).startsWith("/api/files/view/ppt/7/42/images/p2-img2-");
        assertThat(slides.get(2).getBlocks().get(0).getImageUrl()).startsWith("/api/files/view/ppt/7/42/images/p3-img3-");
        assertThat(attemptsByPrompt.get("prompt-1").get()).isEqualTo(1);
        assertThat(attemptsByPrompt.get("prompt-2").get()).isEqualTo(2);
        assertThat(attemptsByPrompt.get("prompt-3").get()).isEqualTo(2);
        // 每张图落 MinIO 后均即时锁内增量落库 checkpoint，防并发读覆盖消失
        verify(deckManager, atLeast(3)).saveSlidesCheckpoint(eq(deck), anyList());
    }

    @Test
    @SuppressWarnings("unchecked")
    void stageTimeoutBudgetGracefullySkipsSlowRemainingImagesWithoutBlockingExport() {
        PptDeckManager deckManager = mock(PptDeckManager.class);
        ObjectStorageManager storageManager = mock(ObjectStorageManager.class);
        ObjectProvider<ObjectStorageManager> storageProvider = mock(ObjectProvider.class);
        when(storageProvider.getIfAvailable()).thenReturn(storageManager);

        WebAgentProperties props = new WebAgentProperties();
        props.getPpt().getImage().setEnabled(true);
        props.getPpt().getImage().setProvider("slow");
        props.getPpt().getImage().setConcurrency(2);
        props.getPpt().getImage().setStaggerDelayMs(0L);
        props.getPpt().getImage().setStageTimeoutSeconds(1);
        props.getPpt().getImage().setSerialCompensationEnabled(true);

        PptImageStrategy slowStrategy = new PptImageStrategy() {
            @Override
            public String getCode() {
                return "slow";
            }

            @Override
            public Optional<ImageAsset> generate(ImagePromptContext ctx, PptThemeDTO theme, double widthPt, double heightPt) {
                if ("fast".equals(ctx.imagePrompt())) {
                    return Optional.of(new ImageAsset(new byte[]{9, 8, 7}, "image/png", ctx.imageCaption()));
                }
                try {
                    Thread.sleep(5_000L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                return Optional.empty();
            }
        };

        PptImageStrategyExecutor executor = new PptImageStrategyExecutor(List.of(slowStrategy), props);
        PptImageResolveProcessor processor = new PptImageResolveProcessor(deckManager, executor, storageProvider, props);

        PptDeckPO deck = new PptDeckPO();
        deck.setId(43L);
        deck.setUserId(7L);
        deck.setTitle("总预算截止测试");
        deck.setThemeId("editorial");
        deck.setStatus(PptDeckStatusEnum.RUNNING.getCode());

        List<PptSlideDTO> slides = List.of(
                slideWithImage(1, "img1", "快图", "fast"),
                slideWithImage(2, "img2", "慢图", "hang"));

        PptPipelineContext ctx = PptPipelineContext.forDeckGenerate(
                deck, null, null, null, new AtomicBoolean(false));
        ctx.setSlides(slides);

        long t0 = System.currentTimeMillis();
        PptStageOutcome outcome = processor.process(ctx);
        long costMs = System.currentTimeMillis() - t0;

        assertThat(outcome.isShortCircuit()).isFalse();
        assertThat(costMs).isLessThan(3_500L);
        assertThat(ctx.getResolvedImages()).containsOnlyKeys("1:img1");
        assertThat(slides.get(0).getBlocks().get(0).getImageUrl()).isNotBlank();
        assertThat(slides.get(1).getBlocks().get(0).getImageUrl()).isNull();
    }

    private static PptSlideDTO slideWithImage(int pageIndex, String blockId, String caption, String prompt) {
        PptBlockDTO block = new PptBlockDTO();
        block.setId(blockId);
        block.setType("image");
        block.setImageCaption(caption);
        block.setImagePrompt(prompt);

        PptFlexNodeDTO root = new PptFlexNodeDTO();
        root.setType("block");
        root.setBlockId(blockId);

        PptSlideDTO slide = new PptSlideDTO();
        slide.setPageIndex(pageIndex);
        slide.setTitle("第 " + pageIndex + " 页");
        slide.setBlocks(List.of(block));
        slide.setLayoutTree(root);
        return slide;
    }
}
