package com.mcc.webagent.processor.ppt;

import com.mcc.webagent.agent.event.PptEventEmitter;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import com.mcc.webagent.common.enums.PptStageEnum;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.po.PptDeckPO;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Stage 2 处理器（{@code order = 700}，仅 {@code DECK_GENERATE}）：
 * 虚拟线程 + {@link Semaphore} 并发填页、断点续做自动跳过已完成页（{@code READY} 与 {@code FALLBACK}）、
 * 溢出自纠降级与 {@code PAUSED} 检查点短路。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
@RequiredArgsConstructor
public class PptSlidesGenerateProcessor implements PptPipelineProcessor {

    private static final Logger logger = LoggerFactory.getLogger(PptSlidesGenerateProcessor.class);

    private final PptDeckManager pptDeckManager;
    private final PptLlmClient pptLlmClient;
    private final WebAgentProperties properties;

    @Override
    public String[] type() {
        return new String[]{PptPipelineSceneEnum.DECK_GENERATE.getCode()};
    }

    @Override
    public int order() {
        return PptProcessorOrder.SLIDES_GENERATE;
    }

    @Override
    public boolean accept(PptPipelineContext context) {
        return context.getDeck() != null
                && context.getDeck().getOutlineJson() != null
                && context.getDeck().getOutlineJson().getSlides() != null
                && !context.getDeck().getOutlineJson().getSlides().isEmpty();
    }

    @Override
    public PptStageOutcome process(PptPipelineContext context) {
        PptDeckPO deck = context.getDeck();
        pptDeckManager.markRunningStage(deck, PptStageEnum.SLIDES);

        List<PptOutlineDTO.SlideOutlineItem> outlineSlides = deck.getOutlineJson().getSlides();
        int totalPages = outlineSlides.size();

        ConcurrentHashMap<Integer, PptSlideDTO> slideMap = new ConcurrentHashMap<>();
        if (deck.getSlidesJson() != null) {
            for (PptSlideDTO existing : deck.getSlidesJson()) {
                if (existing != null && existing.getPageIndex() > 0) {
                    slideMap.put(existing.getPageIndex(), existing);
                }
            }
        }

        List<PptOutlineDTO.SlideOutlineItem> pendingItems = new ArrayList<>();
        int alreadyCompleted = 0;
        for (PptOutlineDTO.SlideOutlineItem item : outlineSlides) {
            PptSlideDTO existing = slideMap.get(item.getPageIndex());
            if (PptDeckManager.isSlideCompleted(existing)) {
                alreadyCompleted++;
                continue;
            }
            if (existing == null) {
                PptSlideDTO placeholder = new PptSlideDTO();
                placeholder.setPageIndex(item.getPageIndex());
                placeholder.setTitle(item.getTitle());
                placeholder.setStatus(PptSlideStatusEnum.PENDING.getCode());
                slideMap.put(item.getPageIndex(), placeholder);
            }
            pendingItems.add(item);
        }

        if (!pendingItems.isEmpty()) {
            AtomicInteger completedCounter = new AtomicInteger(alreadyCompleted);
            int concurrency = Math.max(1, properties.getPpt().getSlideConcurrency());
            Semaphore semaphore = new Semaphore(concurrency);

            try (ExecutorService vte = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<?>> futures = new ArrayList<>(pendingItems.size());
                for (PptOutlineDTO.SlideOutlineItem item : pendingItems) {
                    futures.add(vte.submit(() -> {
                        if (context.isStopRequested()) {
                            return;
                        }
                        boolean acquired = false;
                        try {
                            semaphore.acquire();
                            acquired = true;
                            if (context.isStopRequested()) {
                                return;
                            }
                            PptSlideDTO generated = pptLlmClient.generateSingleSlideWithRepair(
                                    deck, item, context.getTheme(), context.getInstruction(),
                                    context.getEventMapper(), context.getStopRequested());
                            if (generated != null) {
                                slideMap.put(item.getPageIndex(), generated);
                                int readyNow = completedCounter.incrementAndGet();
                                PptEventEmitter.emitSlideReadyFrame(
                                        context.getEventMapper(), deck,
                                        context.getTheme() != null ? context.getTheme().getId() : deck.getThemeId(),
                                        generated, readyNow, totalPages);
                            }
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                        } finally {
                            if (acquired) {
                                semaphore.release();
                            }
                        }
                    }));
                }
                for (Future<?> f : futures) {
                    try {
                        f.get();
                    } catch (Exception e) {
                        logger.warn("单页生成虚拟线程执行异常（已兜底处理）：{}", e.getMessage());
                    }
                }
            }
        }

        List<PptSlideDTO> orderedSlides = assembleOrderedSlides(outlineSlides, slideMap);
        context.setSlides(orderedSlides);

        if (context.isStopRequested()) {
            pptDeckManager.markDeckPaused(deck, PptStageEnum.SLIDES, orderedSlides);
            PptEventEmitter.emitPausedFrame(
                    context.getEventMapper(), deck, PptDeckManager.countCompletedSlides(orderedSlides), totalPages);
            return PptStageOutcome.shortCircuit("stop_requested_in_slides");
        }

        pptDeckManager.saveSlidesCheckpoint(deck, orderedSlides);
        return PptStageOutcome.continued();
    }

    private static List<PptSlideDTO> assembleOrderedSlides(
            List<PptOutlineDTO.SlideOutlineItem> outlineSlides,
            Map<Integer, PptSlideDTO> slideMap) {
        List<PptSlideDTO> ordered = new ArrayList<>(outlineSlides.size());
        for (PptOutlineDTO.SlideOutlineItem item : outlineSlides) {
            PptSlideDTO s = slideMap.get(item.getPageIndex());
            if (s == null) {
                s = new PptSlideDTO();
                s.setPageIndex(item.getPageIndex());
                s.setTitle(item.getTitle());
                s.setStatus(PptSlideStatusEnum.PENDING.getCode());
            }
            ordered.add(s);
        }
        ordered.sort(Comparator.comparingInt(PptSlideDTO::getPageIndex));
        return ordered;
    }
}
