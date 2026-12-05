package com.mcc.webagent.processor.ppt;

import com.mcc.webagent.agent.event.PptEventEmitter;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.PptStageEnum;
import com.mcc.webagent.common.util.PptLayoutUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.strategy.ppt.image.PptImageStrategy;
import com.mcc.webagent.strategy.ppt.image.PptImageStrategyExecutor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Stage 3 处理器（{@code order = 500}，后 5 场景共享）：
 * 虚拟线程 + {@link Semaphore} + 请求起跳错峰并发解析主题配图，失败项自动进入串行兜底补齐，
 * 持久化至 MinIO 缓存，已有缓存直接复用。
 * <ul>
 *   <li>仅 {@code checkpointIntermediateStages == true}（即 {@code DECK_GENERATE}）才写中途 {@code stage = IMAGES} 与中间 {@code slidesJson}</li>
 *   <li>4 个编辑/换主题场景只更新内存 slides 与 MinIO 对象缓存，保证中途失败对 DB 零污染</li>
 *   <li>遇到 {@code stopRequested} 时落库 {@code PAUSED}（保留 {@code stage = IMAGES} 与已回填的 {@code imageUrl}）并发 {@code paused} 帧后短路</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PptImageResolveProcessor implements PptPipelineProcessor {

    private final PptDeckManager pptDeckManager;
    private final PptImageStrategyExecutor imageStrategyExecutor;
    private final ObjectProvider<ObjectStorageManager> storageManagerProvider;
    private final WebAgentProperties properties;

    private record ImageTask(
            PptSlideDTO slide,
            PptBlockDTO block,
            PptImageStrategy.ImagePromptContext ctx,
            double widthPt,
            double heightPt) {

        String cacheKey() {
            return slide.getPageIndex() + ":" + block.getId();
        }
    }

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
        return PptProcessorOrder.IMAGE_RESOLVE;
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
        PptThemeDTO theme = context.getTheme();
        boolean checkpointIntermediate = context.getScene().isCheckpointIntermediateStages();

        if (checkpointIntermediate) {
            pptDeckManager.updateStageCheckpoint(deck, PptStageEnum.IMAGES);
        }

        Map<String, PptImageStrategy.ImageAsset> resolved = new ConcurrentHashMap<>();
        List<ImageTask> tasks = new ArrayList<>();
        ObjectStorageManager storageManager = storageManagerProvider.getIfAvailable();
        String bucket = properties.getMinio().getBucket();

        for (PptSlideDTO slide : slides) {
            if (slide == null || slide.getBlocks() == null) {
                continue;
            }
            Map<String, PptLayoutUtils.RectPt> rects = PptLayoutUtils.solve(slide.getLayoutTree());
            List<String> slideContextPoints = collectSlideKeyPoints(slide);
            for (PptBlockDTO block : slide.getBlocks()) {
                if (block == null || !"image".equalsIgnoreCase(block.getType()) || block.getId() == null) {
                    continue;
                }
                String cacheKey = slide.getPageIndex() + ":" + block.getId();
                if (block.getImageUrl() != null && !block.getImageUrl().isBlank()) {
                    Optional<PptImageStrategy.ImageAsset> cached =
                            loadCachedMinioImage(storageManager, bucket, block.getImageUrl(), block.getImageCaption());
                    if (cached.isPresent()) {
                        resolved.put(cacheKey, cached.get());
                        continue;
                    }
                }
                if (imageStrategyExecutor != null
                        && ((block.getImagePrompt() != null && !block.getImagePrompt().isBlank())
                                || (block.getImageCaption() != null && !block.getImageCaption().isBlank()))) {
                    PptLayoutUtils.RectPt r = rects.get(block.getId());
                    double w = r != null ? r.width() : 420.0;
                    double h = r != null ? r.height() : 260.0;
                    PptImageStrategy.ImagePromptContext promptCtx = new PptImageStrategy.ImagePromptContext(
                            deck.getTitle(),
                            slide.getTitle(),
                            slideContextPoints,
                            block.getImageCaption(),
                            block.getImagePrompt());
                    tasks.add(new ImageTask(slide, block, promptCtx, w, h));
                }
            }
        }

        AtomicBoolean anyImagePersisted = new AtomicBoolean(false);
        ReentrantLock slideCheckpointLock = new ReentrantLock();
        if (!tasks.isEmpty() && !context.isStopRequested()) {
            WebAgentProperties.Ppt.Image imgCfg = properties.getPpt().getImage();
            int imageConcurrency = Math.max(1, imgCfg.getConcurrency());
            long staggerDelayMs = Math.max(0L, imgCfg.getStaggerDelayMs());
            boolean serialCompensation = imgCfg.isSerialCompensationEnabled();
            long stageBudgetSeconds = imgCfg.getStageTimeoutSeconds() > 0 ? imgCfg.getStageTimeoutSeconds() : 180L;
            long stageDeadlineMs = System.currentTimeMillis() + stageBudgetSeconds * 1000L;

            PptEventEmitter.emitStatus(
                    context.getEventMapper(),
                    "正在生成 " + tasks.size() + " 张主题配图素材…");

            Semaphore semaphore = new Semaphore(imageConcurrency);
            ReentrantLock pacingLock = new ReentrantLock();
            AtomicLong nextLaunchAtMs = new AtomicLong(0L);
            Queue<ImageTask> failedTasks = new ConcurrentLinkedQueue<>();
            int totalPages = slides.size();

            try (ExecutorService vte = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<?>> futures = new ArrayList<>(tasks.size());
                for (ImageTask task : tasks) {
                    futures.add(vte.submit(() -> {
                        if (context.isStopRequested() || System.currentTimeMillis() >= stageDeadlineMs) {
                            return;
                        }
                        boolean acquired = false;
                        try {
                            semaphore.acquire();
                            acquired = true;
                            if (context.isStopRequested() || System.currentTimeMillis() >= stageDeadlineMs) {
                                return;
                            }
                            awaitLaunchSlot(pacingLock, nextLaunchAtMs, staggerDelayMs, stageDeadlineMs);
                            if (context.isStopRequested() || System.currentTimeMillis() >= stageDeadlineMs) {
                                return;
                            }
                            boolean ok = resolveAndStoreSingleImage(
                                    context, deck, slides, theme, storageManager, bucket,
                                    resolved, anyImagePersisted, slideCheckpointLock, checkpointIntermediate,
                                    totalPages, task);
                            if (!ok && !context.isStopRequested()) {
                                failedTasks.add(task);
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
                boolean deadlineExceeded = false;
                for (Future<?> f : futures) {
                    if (deadlineExceeded) {
                        f.cancel(true);
                        continue;
                    }
                    long remainingMs = stageDeadlineMs - System.currentTimeMillis();
                    if (remainingMs <= 0L) {
                        deadlineExceeded = true;
                        f.cancel(true);
                        continue;
                    }
                    try {
                        f.get(remainingMs, TimeUnit.MILLISECONDS);
                    } catch (TimeoutException te) {
                        deadlineExceeded = true;
                        f.cancel(true);
                        log.warn("PPT 配图首轮并发达到总时长预算上限（{}s），优雅跳过剩余超时图进入导出：deckId={}",
                                stageBudgetSeconds, deck.getId());
                    } catch (Exception e) {
                        log.warn("并发配图任务执行异常（已降级矢量占位）：{}", e.getMessage());
                    }
                }
            }

            List<String> stillMissing = new ArrayList<>();
            if (!failedTasks.isEmpty()
                    && !context.isStopRequested()
                    && serialCompensation
                    && imgCfg.isEnabled()
                    && System.currentTimeMillis() < stageDeadlineMs) {
                log.info("PPT 配图首轮并发有 {} 张未生成，进入串行补偿阶段：deckId={}",
                        failedTasks.size(), deck.getId());
                PptEventEmitter.emitStatus(
                        context.getEventMapper(),
                        "正在串行补齐剩余 " + failedTasks.size() + " 张主题配图…");
                long cooldownMs = Math.min(3000L, staggerDelayMs * 2L);
                long remainingBeforeCooldown = stageDeadlineMs - System.currentTimeMillis();
                if (cooldownMs > 0L && remainingBeforeCooldown > cooldownMs) {
                    try {
                        Thread.sleep(cooldownMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }
                for (ImageTask retryTask : failedTasks) {
                    if (context.isStopRequested() || Thread.currentThread().isInterrupted()) {
                        break;
                    }
                    if (System.currentTimeMillis() >= stageDeadlineMs) {
                        log.warn("PPT 配图串行补偿触达总时长预算上限（{}s），跳过剩余配图：deckId={}",
                                stageBudgetSeconds, deck.getId());
                        stillMissing.add(retryTask.cacheKey());
                        continue;
                    }
                    boolean recovered = resolveAndStoreSingleImage(
                            context, deck, slides, theme, storageManager, bucket,
                            resolved, anyImagePersisted, slideCheckpointLock, checkpointIntermediate,
                            totalPages, retryTask);
                    if (!recovered) {
                        stillMissing.add(retryTask.cacheKey());
                    }
                    if (staggerDelayMs > 0L
                            && !context.isStopRequested()
                            && System.currentTimeMillis() + staggerDelayMs < stageDeadlineMs) {
                        try {
                            Thread.sleep(staggerDelayMs);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
            } else {
                for (ImageTask failed : failedTasks) {
                    stillMissing.add(failed.cacheKey());
                }
            }

            for (ImageTask task : tasks) {
                if (!resolved.containsKey(task.cacheKey()) && !stillMissing.contains(task.cacheKey())) {
                    stillMissing.add(task.cacheKey());
                }
            }

            int successCount = tasks.size() - stillMissing.size();
            if (stillMissing.isEmpty()) {
                log.info("PPT 配图全部解析成功：deckId={}, total={}", deck.getId(), tasks.size());
            } else {
                log.warn("PPT 配图解析完成（存在降级占位）：deckId={}, total={}, success={}, missing={}",
                        deck.getId(), tasks.size(), successCount, stillMissing);
            }
        }

        context.setResolvedImages(resolved);

        if (checkpointIntermediate && context.isStopRequested()) {
            pptDeckManager.markDeckPaused(deck, PptStageEnum.IMAGES, slides);
            PptEventEmitter.emitPausedFrame(
                    context.getEventMapper(), deck,
                    PptDeckManager.countCompletedSlides(slides), slides.size());
            return PptStageOutcome.shortCircuit("stop_requested_in_images");
        }

        if (anyImagePersisted.get() && checkpointIntermediate) {
            pptDeckManager.saveSlidesCheckpoint(deck, slides);
        }

        return PptStageOutcome.continued();
    }

    private boolean resolveAndStoreSingleImage(
            PptPipelineContext context,
            PptDeckPO deck,
            List<PptSlideDTO> slides,
            PptThemeDTO theme,
            ObjectStorageManager storageManager,
            String bucket,
            Map<String, PptImageStrategy.ImageAsset> resolved,
            AtomicBoolean anyImagePersisted,
            ReentrantLock slideCheckpointLock,
            boolean checkpointIntermediate,
            int totalPages,
            ImageTask task) {
        Optional<PptImageStrategy.ImageAsset> assetOpt = imageStrategyExecutor.resolve(
                task.ctx(), theme, task.widthPt(), task.heightPt());
        if (assetOpt.isEmpty()) {
            return false;
        }
        PptImageStrategy.ImageAsset asset = assetOpt.get();
        resolved.put(task.cacheKey(), asset);

        if (storageManager != null && asset.bytes() != null && asset.bytes().length > 0) {
            String ext = (asset.contentType() != null && asset.contentType().contains("jpeg"))
                    ? "jpg" : "png";
            String safeBlockId = task.block().getId().replaceAll("[^a-zA-Z0-9_-]", "_");
            String objKey = "ppt/" + deck.getUserId() + "/" + deck.getId()
                    + "/images/p" + task.slide().getPageIndex() + "-" + safeBlockId
                    + "-" + System.currentTimeMillis() + "." + ext;
            try {
                storageManager.ensureBucket(bucket);
                storageManager.putBytes(bucket, objKey, asset.bytes(),
                        asset.contentType() != null ? asset.contentType() : "image/png");
                slideCheckpointLock.lock();
                try {
                    task.block().setImageUrl("/api/files/view/" + objKey);
                    anyImagePersisted.set(true);
                    if (checkpointIntermediate) {
                        pptDeckManager.saveSlidesCheckpoint(deck, slides);
                    }
                    PptEventEmitter.emitSlideReadyFrame(
                            context.getEventMapper(), deck,
                            theme != null ? theme.getId() : deck.getThemeId(),
                            task.slide(), PptDeckManager.countCompletedSlides(slides), totalPages);
                } finally {
                    slideCheckpointLock.unlock();
                }
            } catch (Exception uploadEx) {
                log.warn("PPT AI 配图转存 MinIO 失败（PPTX 内嵌不受影响）：key={}, err={}",
                        objKey, uploadEx.getMessage());
            }
        }
        return true;
    }

    private static void awaitLaunchSlot(
            ReentrantLock lock, AtomicLong nextLaunchAtMs, long staggerDelayMs, long stageDeadlineMs)
            throws InterruptedException {
        if (staggerDelayMs <= 0L) {
            return;
        }
        long sleepMs;
        lock.lock();
        try {
            long now = System.currentTimeMillis();
            long scheduled = Math.max(now, nextLaunchAtMs.get());
            nextLaunchAtMs.set(scheduled + staggerDelayMs);
            sleepMs = scheduled - now;
        } finally {
            lock.unlock();
        }
        long remaining = stageDeadlineMs - System.currentTimeMillis();
        if (sleepMs > 0L && remaining > 0L) {
            Thread.sleep(Math.min(sleepMs, remaining));
        }
    }

    private Optional<PptImageStrategy.ImageAsset> loadCachedMinioImage(
            ObjectStorageManager storageManager, String bucket, String imageUrl, String caption) {
        if (storageManager == null || imageUrl == null || !imageUrl.startsWith("/api/files/view/")) {
            return Optional.empty();
        }
        String objectKey = imageUrl.substring("/api/files/view/".length());
        int queryIdx = objectKey.indexOf('?');
        if (queryIdx >= 0) {
            objectKey = objectKey.substring(0, queryIdx);
        }
        if (objectKey.isBlank() || objectKey.contains("..")) {
            return Optional.empty();
        }
        try (InputStream in = storageManager.getObject(bucket, objectKey)) {
            if (in == null) {
                return Optional.empty();
            }
            byte[] bytes = in.readAllBytes();
            if (bytes.length == 0) {
                return Optional.empty();
            }
            String ct = objectKey.endsWith(".jpg") || objectKey.endsWith(".jpeg") ? "image/jpeg" : "image/png";
            return Optional.of(new PptImageStrategy.ImageAsset(bytes, ct, caption));
        } catch (Exception e) {
            log.debug("回读已缓存 PPT 配图失败，将重新生成：key={}, err={}", objectKey, e.getMessage());
            return Optional.empty();
        }
    }

    private static List<String> collectSlideKeyPoints(PptSlideDTO slide) {
        if (slide == null || slide.getBlocks() == null || slide.getBlocks().isEmpty()) {
            return List.of();
        }
        List<String> points = new ArrayList<>(4);
        for (PptBlockDTO block : slide.getBlocks()) {
            if (block == null || "image".equalsIgnoreCase(block.getType())) {
                continue;
            }
            if (block.getItems() != null && !block.getItems().isEmpty()) {
                for (String item : block.getItems()) {
                    if (item != null && !item.isBlank()) {
                        points.add(truncateContext(item.trim(), 40));
                        if (points.size() >= 4) {
                            return points;
                        }
                    }
                }
            }
            if (block.getKpiValue() != null && !block.getKpiValue().isBlank()) {
                String kpi = ((block.getKpiLabel() != null ? block.getKpiLabel().trim() + " " : "")
                        + block.getKpiValue().trim()).trim();
                points.add(truncateContext(kpi, 40));
                if (points.size() >= 4) {
                    return points;
                }
            }
            if (block.getText() != null && !block.getText().isBlank()) {
                points.add(truncateContext(block.getText().trim(), 40));
                if (points.size() >= 4) {
                    return points;
                }
            }
            if (block.getTitle() != null && !block.getTitle().isBlank() && points.size() < 4) {
                points.add(truncateContext(block.getTitle().trim(), 32));
                if (points.size() >= 4) {
                    return points;
                }
            }
        }
        return points;
    }

    private static String truncateContext(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) {
            return s == null ? "" : s;
        }
        return s.substring(0, maxLen) + "…";
    }
}
