package com.mcc.webagent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.agent.config.ModelFactory;
import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import com.mcc.webagent.common.enums.PptStageEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.DocumentIngestManager;
import com.mcc.webagent.manager.ObjectStorageManager;
import com.mcc.webagent.manager.PptCatalogManager;
import com.mcc.webagent.manager.PptJsonNormalizer;
import com.mcc.webagent.manager.PptLayoutSolverManager;
import com.mcc.webagent.manager.PptxRenderManager;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.mapper.ArtifactMapper;
import com.mcc.webagent.mapper.PptDeckMapper;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptSourceSectionDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.model.po.ArtifactPO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.model.request.SwitchPptThemeRequest;
import com.mcc.webagent.model.request.UpdatePptOutlineRequest;
import com.mcc.webagent.model.request.UpdatePptSlideRequest;
import com.mcc.webagent.model.vo.PptDeckVO;
import com.mcc.webagent.service.PptService;
import com.mcc.webagent.strategy.PptImageProvider;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * {@link PptService} 默认实现：
 * 采用显式正交阶段 DAG（{@code executeOutlineStage} → {@code executeSlidesStage} → {@code executeImagesStage} → {@code executeRenderStage}），
 * 阶段边界落库检查点、支持中途暂停 {@code PAUSED} 断点续做、单页溢出自纠与 {@code FALLBACK} 容错降级、
 * 单 Deck 维护单条稳定 {@code artifact} 行及画布直改同步重渲染。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Service
@RequiredArgsConstructor
public class PptServiceImpl implements PptService {

    private static final Logger logger = LoggerFactory.getLogger(PptServiceImpl.class);
    private static final String PPTX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.presentationml.presentation";
    private static final String JSONB_TYPE_HANDLER_MAPPING =
            "typeHandler=com.mcc.webagent.config.PgJsonbTypeHandler";
    private static final int DEFAULT_SLIDE_COUNT = 8;
    private static final int MIN_SLIDE_COUNT = 3;
    private static final int MAX_ERROR_MSG_LENGTH = 500;

    private final PptDeckMapper pptDeckMapper;
    private final ArtifactMapper artifactMapper;
    private final PptCatalogManager catalogManager;
    private final PptJsonNormalizer normalizer;
    private final PptLayoutSolverManager layoutSolver;
    private final DocumentIngestManager documentIngestManager;
    private final PptImageProvider imageProvider;
    private final PptxRenderManager renderManager;
    private final TurnPersistenceManager turnPersistenceManager;
    private final ModelFactory modelFactory;
    private final ObjectProvider<ObjectStorageManager> storageManagerProvider;
    private final WebAgentProperties properties;
    @Qualifier("jackson2ObjectMapper")
    private final ObjectMapper jackson2;
    private final ConcurrentHashMap<Long, Object> deckEditLocks = new ConcurrentHashMap<>(16);

    @Override
    public List<PptThemeDTO> listThemes() {
        return catalogManager.listThemes();
    }

    @Override
    public PptDeckVO getByConversation(Long userId, Long conversationId) {
        if (conversationId == null || conversationId <= 0L) {
            return null;
        }
        PptDeckPO deck = findByConversationId(conversationId);
        if (deck == null) {
            return null;
        }
        if (!Objects.equals(userId, deck.getUserId())) {
            throw BusinessException.forbidden("无权访问该演示文稿");
        }
        return toDeckVO(deck);
    }

    @Override
    public PptDeckVO getByArtifactId(Long userId, Long artifactId) {
        if (artifactId == null || artifactId <= 0L) {
            throw BusinessException.badRequest("产物 ID 非法");
        }
        PptDeckPO deck = pptDeckMapper.selectOne(new LambdaQueryWrapper<PptDeckPO>()
                .eq(PptDeckPO::getArtifactId, artifactId)
                .last("LIMIT 1"));
        if (deck == null) {
            throw BusinessException.notFound("未找到关联的 PPT 演示文稿：" + artifactId);
        }
        if (!Objects.equals(userId, deck.getUserId())) {
            throw BusinessException.forbidden("无权访问该演示文稿");
        }
        return toDeckVO(deck);
    }

    @Override
    public PptDeckVO generateOutline(
            Long userId,
            Long conversationId,
            Long turnId,
            String topic,
            Integer slideCount,
            String themeId,
            List<Long> attachmentIds,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested) {

        return executeOutlineStage(
                userId, conversationId, turnId, topic, slideCount, themeId,
                attachmentIds, eventMapper, stopRequested);
    }

    @Override
    public PptDeckVO generateDeck(
            Long userId,
            Long conversationId,
            Long turnId,
            String instruction,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested) {

        PptDeckPO deck = requireOwnedDeckByConversation(userId, conversationId);
        if (deck.getOutlineJson() == null
                || deck.getOutlineJson().getSlides() == null
                || deck.getOutlineJson().getSlides().isEmpty()) {
            throw BusinessException.badRequest("请先生成 PPT 大纲后再生成完整幻灯片");
        }

        PptThemeDTO theme = catalogManager.getThemeOrDefault(deck.getThemeId());
        ensureStableArtifact(deck, turnId);

        try {
            // Stage 2: SLIDES（虚拟线程并发 + PAUSED 断点续做 + 单页 FALLBACK 降级）
            SlidesStageOutcome slidesOutcome = executeSlidesStage(deck, theme, instruction, eventMapper, stopRequested);
            if (slidesOutcome.paused()) {
                return toDeckVO(deck);
            }

            // Stage 3: IMAGES（Java 21 虚拟线程并发调用 qwen-image-3.0-pro 生图 + MinIO 持久化缓存 + 实时推图）
            Map<String, PptImageProvider.ImageAsset> resolvedImages =
                    executeImagesStage(deck, slidesOutcome.slides(), theme, eventMapper, stopRequested);

            // Stage 4: RENDER（原生 POI 渲染 + 回读验证 + 上传 v{rev}.pptx + 原地更新唯一 artifact）
            executeRenderStage(deck, slidesOutcome.slides(), theme, resolvedImages, eventMapper);
            return toDeckVO(deck);
        } catch (Exception ex) {
            markDeckFailed(deck, ex, eventMapper);
            if (ex instanceof BusinessException be) {
                throw be;
            }
            throw BusinessException.of(ErrorCodeEnum.SYSTEM_ERROR, "PPT 生成失败：" + safeErrorMsg(ex), ex);
        }
    }

    @Override
    public PptDeckVO editSlideByAgent(
            Long userId,
            Long conversationId,
            int pageIndex,
            String instruction,
            AgentEventMapper eventMapper) {

        PptDeckPO initialDeck = requireOwnedDeckByConversation(userId, conversationId);
        Object lock = deckEditLocks.computeIfAbsent(initialDeck.getId(), k -> new Object());
        synchronized (lock) {
            PptDeckPO deck = requireOwnedDeckByConversation(userId, conversationId);
            List<PptSlideDTO> slides = deck.getSlidesJson() != null
                    ? new ArrayList<>(deck.getSlidesJson())
                    : new ArrayList<>();
            if (slides.isEmpty()) {
                throw BusinessException.badRequest("当前演示文稿尚未生成幻灯片页面，请先生成完整 PPT");
            }
            int targetIdx = findSlideListIndex(slides, pageIndex);
            if (targetIdx < 0) {
                throw BusinessException.badRequest("指定页码不存在：" + pageIndex);
            }

            PptThemeDTO theme = catalogManager.getThemeOrDefault(deck.getThemeId());
            PptSlideDTO existingSlide = slides.get(targetIdx);
            PptOutlineDTO.SlideOutlineItem outlineItem = findOutlineItem(deck.getOutlineJson(), pageIndex);

            PptSlideDTO updatedSlide = rewriteSingleSlideWithRepair(
                    deck, existingSlide, outlineItem, theme, instruction, eventMapper);
            slides.set(targetIdx, updatedSlide);

            if (eventMapper != null) {
                emitSlideReadyFrame(eventMapper, deck, updatedSlide, countCompletedSlides(slides), slides.size());
            }

            ensureStableArtifact(deck, null);
            Map<String, PptImageProvider.ImageAsset> resolvedImages =
                    executeImagesStage(deck, slides, theme, eventMapper, null);
            executeRenderStage(deck, slides, theme, resolvedImages, eventMapper);
            return toDeckVO(deck);
        }
    }

    @Override
    public PptDeckVO switchThemeByAgent(
            Long userId,
            Long conversationId,
            String themeId,
            AgentEventMapper eventMapper) {

        PptDeckPO initialDeck = requireOwnedDeckByConversation(userId, conversationId);
        Object lock = deckEditLocks.computeIfAbsent(initialDeck.getId(), k -> new Object());
        synchronized (lock) {
            PptDeckPO deck = requireOwnedDeckByConversation(userId, conversationId);
            if (!catalogManager.hasTheme(themeId)) {
                throw BusinessException.badRequest("不支持的主题 ID：" + themeId);
            }
            String normalizedThemeId = themeId.trim();
            deck.setThemeId(normalizedThemeId);

            if (hasRenderedOrGeneratedSlides(deck)) {
                PptThemeDTO theme = catalogManager.getThemeOrDefault(normalizedThemeId);
                ensureStableArtifact(deck, null);
                Map<String, PptImageProvider.ImageAsset> resolvedImages =
                        executeImagesStage(deck, deck.getSlidesJson(), theme, eventMapper, null);
                executeRenderStage(deck, deck.getSlidesJson(), theme, resolvedImages, eventMapper);
            } else {
                int nextRev = nextRevision(deck);
                deck.setRevision(nextRev);
                deck.setUpdatedAt(OffsetDateTime.now());
                pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                        .eq(PptDeckPO::getId, deck.getId())
                        .set(PptDeckPO::getThemeId, normalizedThemeId)
                        .set(PptDeckPO::getRevision, nextRev)
                        .set(PptDeckPO::getUpdatedAt, deck.getUpdatedAt()));
                if (eventMapper != null) {
                    emitOutlineFrame(eventMapper, deck);
                }
            }
            return toDeckVO(deck);
        }
    }

    @Override
    public PptDeckVO updateOutline(Long userId, Long deckId, UpdatePptOutlineRequest request) {
        if (request == null || request.getOutline() == null) {
            throw BusinessException.badRequest("大纲内容不能为空");
        }
        PptDeckPO deck = requireOwnedDeckById(userId, deckId);
        assertMutableForCanvas(deck, request.getRevision());

        PptOutlineDTO outline = request.getOutline();
        int maxSlides = properties.getPpt().getMaxSlides();
        if (outline.getSlides() == null || outline.getSlides().isEmpty()) {
            throw BusinessException.badRequest("大纲至少需包含 1 页");
        }
        if (outline.getSlides().size() > maxSlides) {
            throw BusinessException.badRequest("幻灯片页数不能超过 " + maxSlides + " 页");
        }
        for (int i = 0; i < outline.getSlides().size(); i++) {
            outline.getSlides().get(i).setPageIndex(i + 1);
        }

        String nextTitle = (request.getTitle() != null && !request.getTitle().isBlank())
                ? request.getTitle().trim()
                : ((outline.getTitle() != null && !outline.getTitle().isBlank())
                        ? outline.getTitle().trim()
                        : deck.getTitle());
        outline.setTitle(nextTitle);

        String nextThemeId = deck.getThemeId();
        if (request.getThemeId() != null && !request.getThemeId().isBlank()) {
            if (!catalogManager.hasTheme(request.getThemeId())) {
                throw BusinessException.badRequest("不支持的主题 ID：" + request.getThemeId());
            }
            nextThemeId = request.getThemeId().trim();
        }

        int nextRev = nextRevision(deck);
        OffsetDateTime now = OffsetDateTime.now();
        deck.setTitle(nextTitle);
        deck.setThemeId(nextThemeId);
        deck.setOutlineJson(outline);
        deck.setRevision(nextRev);
        deck.setUpdatedAt(now);

        pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                .eq(PptDeckPO::getId, deck.getId())
                .set(PptDeckPO::getTitle, nextTitle)
                .set(PptDeckPO::getThemeId, nextThemeId)
                .set(PptDeckPO::getOutlineJson, outline, JSONB_TYPE_HANDLER_MAPPING)
                .set(PptDeckPO::getRevision, nextRev)
                .set(PptDeckPO::getUpdatedAt, now));
        return toDeckVO(deck);
    }

    @Override
    public PptDeckVO updateSlide(Long userId, Long deckId, UpdatePptSlideRequest request) {
        if (request == null || request.getSlide() == null) {
            throw BusinessException.badRequest("页面内容不能为空");
        }
        PptDeckPO deck = requireOwnedDeckById(userId, deckId);
        assertMutableForCanvas(deck, request.getRevision());

        List<PptSlideDTO> slides = deck.getSlidesJson() != null
                ? new ArrayList<>(deck.getSlidesJson())
                : new ArrayList<>();
        if (slides.isEmpty()) {
            throw BusinessException.badRequest("当前演示文稿尚未生成幻灯片，无法微调单页");
        }
        int targetPage = request.getPageIndex() != null && request.getPageIndex() > 0
                ? request.getPageIndex()
                : request.getSlide().getPageIndex();
        int idx = findSlideListIndex(slides, targetPage);
        if (idx < 0) {
            throw BusinessException.badRequest("指定页码不存在：" + targetPage);
        }

        PptSlideDTO normalized = normalizer.normalizeSlide(request.getSlide(), targetPage);
        normalized.setStatus(PptSlideStatusEnum.READY.getCode());
        slides.set(idx, normalized);

        PptThemeDTO theme = catalogManager.getThemeOrDefault(deck.getThemeId());
        ensureStableArtifact(deck, null);
        if (!PptDeckStatusEnum.OUTLINE_DRAFT.matches(deck.getStatus())) {
            Map<String, PptImageProvider.ImageAsset> resolvedImages = executeImagesStage(deck, slides, theme);
            renderUploadAndUpdateArtifact(deck, slides, theme, resolvedImages);
        } else {
            int nextRev = nextRevision(deck);
            OffsetDateTime now = OffsetDateTime.now();
            deck.setSlidesJson(slides);
            deck.setRevision(nextRev);
            deck.setUpdatedAt(now);
            pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                    .eq(PptDeckPO::getId, deck.getId())
                    .set(PptDeckPO::getSlidesJson, slides, JSONB_TYPE_HANDLER_MAPPING)
                    .set(PptDeckPO::getRevision, nextRev)
                    .set(PptDeckPO::getUpdatedAt, now));
        }
        return toDeckVO(deck);
    }

    @Override
    public PptDeckVO switchTheme(Long userId, Long deckId, SwitchPptThemeRequest request) {
        if (request == null || request.getThemeId() == null || request.getThemeId().isBlank()) {
            throw BusinessException.badRequest("themeId 不能为空");
        }
        PptDeckPO deck = requireOwnedDeckById(userId, deckId);
        assertMutableForCanvas(deck, request.getRevision());
        if (!catalogManager.hasTheme(request.getThemeId())) {
            throw BusinessException.badRequest("不支持的主题 ID：" + request.getThemeId());
        }

        String nextThemeId = request.getThemeId().trim();
        deck.setThemeId(nextThemeId);
        if (hasRenderedOrGeneratedSlides(deck)) {
            PptThemeDTO theme = catalogManager.getThemeOrDefault(nextThemeId);
            ensureStableArtifact(deck, null);
            Map<String, PptImageProvider.ImageAsset> resolvedImages =
                    executeImagesStage(deck, deck.getSlidesJson(), theme);
            renderUploadAndUpdateArtifact(deck, deck.getSlidesJson(), theme, resolvedImages);
        } else {
            int nextRev = nextRevision(deck);
            OffsetDateTime now = OffsetDateTime.now();
            deck.setRevision(nextRev);
            deck.setUpdatedAt(now);
            pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                    .eq(PptDeckPO::getId, deck.getId())
                    .set(PptDeckPO::getThemeId, nextThemeId)
                    .set(PptDeckPO::getRevision, nextRev)
                    .set(PptDeckPO::getUpdatedAt, now));
        }
        return toDeckVO(deck);
    }

    @Override
    public String buildAgentDeckSummary(Long userId, Long conversationId) {
        if (conversationId == null || conversationId <= 0L) {
            return "";
        }
        PptDeckPO deck = findByConversationId(conversationId);
        if (deck == null || !Objects.equals(userId, deck.getUserId())) {
            return "";
        }
        StringBuilder sb = new StringBuilder(256);
        sb.append("deckId=").append(deck.getId())
                .append(", title=").append(deck.getTitle())
                .append(", status=").append(deck.getStatus())
                .append(", stage=").append(deck.getStage())
                .append(", themeId=").append(deck.getThemeId())
                .append(", revision=").append(deck.getRevision());
        if (deck.getErrorMsg() != null && !deck.getErrorMsg().isBlank()) {
            sb.append(", errorMsg=").append(deck.getErrorMsg());
        }
        sb.append('\n');

        List<PptSlideDTO> slides = deck.getSlidesJson();
        if (slides != null && !slides.isEmpty()) {
            sb.append("slides:\n");
            for (PptSlideDTO s : slides) {
                sb.append("  - #").append(s.getPageIndex())
                        .append(" [").append(s.getStatus()).append("] ")
                        .append(s.getTitle()).append('\n');
            }
        } else if (deck.getOutlineJson() != null && deck.getOutlineJson().getSlides() != null) {
            sb.append("outline_slides:\n");
            for (PptOutlineDTO.SlideOutlineItem item : deck.getOutlineJson().getSlides()) {
                sb.append("  - #").append(item.getPageIndex())
                        .append(" [OUTLINE] ").append(item.getTitle()).append('\n');
            }
        }
        return sb.toString().trim();
    }

    // ==================== 正交 DAG 阶段方法 ====================

    /**
     * Stage 1: OUTLINE（解析参考文档缓存 source_summary + 调用 PPT 模型生成大纲 + Upsert ppt_deck + 单稳定 artifact）。
     */
    protected PptDeckVO executeOutlineStage(
            Long userId,
            Long conversationId,
            Long turnId,
            String topic,
            Integer slideCount,
            String themeId,
            List<Long> attachmentIds,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested) {

        if (topic == null || topic.isBlank()) {
            throw BusinessException.badRequest("PPT 主题不能为空");
        }
        int maxSlides = properties.getPpt().getMaxSlides();
        int targetSlides = (slideCount != null && slideCount >= MIN_SLIDE_COUNT)
                ? Math.min(slideCount, maxSlides)
                : Math.min(DEFAULT_SLIDE_COUNT, maxSlides);
        PptThemeDTO theme = catalogManager.getThemeOrDefault(themeId);

        List<PptSourceSectionDTO> sections = Collections.emptyList();
        if (attachmentIds != null && !attachmentIds.isEmpty()) {
            sections = documentIngestManager.ingestAttachments(userId, conversationId, attachmentIds);
        }

        String sysPrompt = buildOutlineSystemPrompt();
        String userPrompt = buildOutlineUserPrompt(topic, targetSlides, theme, sections);
        String rawJson = invokeStructuredModel(ModelSlotEnum.PPT, sysPrompt, userPrompt, eventMapper);
        PptOutlineDTO outline = normalizer.parseAndNormalizeOutline(rawJson, topic.trim(), maxSlides);

        OffsetDateTime now = OffsetDateTime.now();
        PptDeckPO existing = findByConversationId(conversationId);
        if (existing != null) {
            if (!Objects.equals(userId, existing.getUserId())) {
                throw BusinessException.forbidden("无权修改该会话的演示文稿");
            }
            ensureStableArtifact(existing, turnId);
            int nextRev = nextRevision(existing);
            List<PptSourceSectionDTO> effectiveSources = !sections.isEmpty()
                    ? sections
                    : (existing.getSourceSummary() != null ? existing.getSourceSummary() : Collections.emptyList());

            existing.setTitle(outline.getTitle());
            existing.setThemeId(theme.getId());
            existing.setStatus(PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
            existing.setStage(PptStageEnum.OUTLINE.getCode());
            existing.setErrorMsg(null);
            existing.setOutlineJson(outline);
            existing.setSlidesJson(Collections.emptyList());
            existing.setSourceSummary(effectiveSources);
            existing.setRevision(nextRev);
            existing.setUpdatedAt(now);

            pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                    .eq(PptDeckPO::getId, existing.getId())
                    .set(PptDeckPO::getArtifactId, existing.getArtifactId())
                    .set(PptDeckPO::getTitle, existing.getTitle())
                    .set(PptDeckPO::getThemeId, existing.getThemeId())
                    .set(PptDeckPO::getStatus, existing.getStatus())
                    .set(PptDeckPO::getStage, existing.getStage())
                    .set(PptDeckPO::getErrorMsg, null)
                    .set(PptDeckPO::getOutlineJson, outline, JSONB_TYPE_HANDLER_MAPPING)
                    .set(PptDeckPO::getSlidesJson, Collections.emptyList(), JSONB_TYPE_HANDLER_MAPPING)
                    .set(PptDeckPO::getSourceSummary, effectiveSources, JSONB_TYPE_HANDLER_MAPPING)
                    .set(PptDeckPO::getRevision, nextRev)
                    .set(PptDeckPO::getUpdatedAt, now));

            updateArtifactOutlineMeta(existing);
            if (eventMapper != null) {
                emitOutlineFrame(eventMapper, existing);
            }
            return toDeckVO(existing);
        }

        ArtifactPO artifact = createInitialPptArtifact(userId, conversationId, turnId, outline.getTitle(), now);
        PptDeckPO created = new PptDeckPO();
        created.setUserId(userId);
        created.setConversationId(conversationId);
        created.setArtifactId(artifact.getId());
        created.setTitle(outline.getTitle());
        created.setThemeId(theme.getId());
        created.setStatus(PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
        created.setStage(PptStageEnum.OUTLINE.getCode());
        created.setErrorMsg(null);
        created.setOutlineJson(outline);
        created.setSlidesJson(Collections.emptyList());
        created.setSourceSummary(sections);
        created.setRevision(1);
        created.setCreatedAt(now);
        created.setUpdatedAt(now);
        pptDeckMapper.insert(created);

        updateArtifactOutlineMeta(created);
        if (eventMapper != null) {
            emitOutlineFrame(eventMapper, created);
        }
        return toDeckVO(created);
    }

    private record SlidesStageOutcome(List<PptSlideDTO> slides, boolean paused) {
    }

    /**
     * Stage 2: SLIDES（读取库内 source_summary，跳过已 READY 页，虚拟线程 + Semaphore 并发填页 + 1 轮自纠 + FALLBACK 降级）。
     */
    protected SlidesStageOutcome executeSlidesStage(
            PptDeckPO deck,
            PptThemeDTO theme,
            String instruction,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested) {

        OffsetDateTime startTs = OffsetDateTime.now();
        deck.setStatus(PptDeckStatusEnum.RUNNING.getCode());
        deck.setStage(PptStageEnum.SLIDES.getCode());
        deck.setErrorMsg(null);
        deck.setUpdatedAt(startTs);
        pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                .eq(PptDeckPO::getId, deck.getId())
                .set(PptDeckPO::getStatus, PptDeckStatusEnum.RUNNING.getCode())
                .set(PptDeckPO::getStage, PptStageEnum.SLIDES.getCode())
                .set(PptDeckPO::getErrorMsg, null)
                .set(PptDeckPO::getUpdatedAt, startTs));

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
        int alreadyReady = 0;
        for (PptOutlineDTO.SlideOutlineItem item : outlineSlides) {
            PptSlideDTO existing = slideMap.get(item.getPageIndex());
            if (existing != null && PptSlideStatusEnum.READY.matches(existing.getStatus())) {
                alreadyReady++;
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

        AtomicInteger completedCounter = new AtomicInteger(alreadyReady);
        int concurrency = Math.max(1, properties.getPpt().getSlideConcurrency());
        Semaphore semaphore = new Semaphore(concurrency);

        try (ExecutorService vte = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(pendingItems.size());
            for (PptOutlineDTO.SlideOutlineItem item : pendingItems) {
                futures.add(vte.submit(() -> {
                    if (isStopped(stopRequested)) {
                        return;
                    }
                    boolean acquired = false;
                    try {
                        semaphore.acquire();
                        acquired = true;
                        if (isStopped(stopRequested)) {
                            return;
                        }
                        PptSlideDTO generated = generateSingleSlideWithRepair(
                                deck, item, theme, instruction, eventMapper, stopRequested);
                        if (generated != null) {
                            slideMap.put(item.getPageIndex(), generated);
                            int readyNow = completedCounter.incrementAndGet();
                            if (eventMapper != null) {
                                emitSlideReadyFrame(eventMapper, deck, generated, readyNow, totalPages);
                            }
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

        List<PptSlideDTO> orderedSlides = assembleOrderedSlides(outlineSlides, slideMap);
        deck.setSlidesJson(orderedSlides);

        if (isStopped(stopRequested)) {
            OffsetDateTime pauseTs = OffsetDateTime.now();
            deck.setStatus(PptDeckStatusEnum.PAUSED.getCode());
            deck.setStage(PptStageEnum.SLIDES.getCode());
            deck.setErrorMsg(null);
            deck.setUpdatedAt(pauseTs);
            pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                    .eq(PptDeckPO::getId, deck.getId())
                    .set(PptDeckPO::getStatus, PptDeckStatusEnum.PAUSED.getCode())
                    .set(PptDeckPO::getStage, PptStageEnum.SLIDES.getCode())
                    .set(PptDeckPO::getSlidesJson, orderedSlides, JSONB_TYPE_HANDLER_MAPPING)
                    .set(PptDeckPO::getUpdatedAt, pauseTs));
            if (eventMapper != null) {
                Map<String, Object> meta = new LinkedHashMap<>(8);
                meta.put("stage", "paused");
                meta.put("deckId", deck.getId());
                meta.put("status", PptDeckStatusEnum.PAUSED.getCode());
                meta.put("themeId", deck.getThemeId());
                meta.put("readyPages", countCompletedSlides(orderedSlides));
                meta.put("totalPages", totalPages);
                eventMapper.emitArtifactUpdate(
                        deck.getArtifactId(), ArtifactKindEnum.PPT, ArtifactStatusEnum.GENERATING,
                        deck.getTitle(), null, deck.getRevision(), null, null, meta);
            }
            return new SlidesStageOutcome(orderedSlides, true);
        }

        OffsetDateTime doneTs = OffsetDateTime.now();
        deck.setUpdatedAt(doneTs);
        pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                .eq(PptDeckPO::getId, deck.getId())
                .set(PptDeckPO::getSlidesJson, orderedSlides, JSONB_TYPE_HANDLER_MAPPING)
                .set(PptDeckPO::getUpdatedAt, doneTs));
        return new SlidesStageOutcome(orderedSlides, false);
    }

    /**
     * Stage 3: IMAGES（Java 21 虚拟线程 + Semaphore 并发调用 {@code qwen-image-3.0-pro} 生成配图，
     * 立即转存 MinIO 永久对象键并回填 {@code block.imageUrl} 推送实时预览，已有缓存图片直接复用避免重复生图）。
     */
    protected Map<String, PptImageProvider.ImageAsset> executeImagesStage(
            PptDeckPO deck, List<PptSlideDTO> slides, PptThemeDTO theme) {
        return executeImagesStage(deck, slides, theme, null, null);
    }

    protected Map<String, PptImageProvider.ImageAsset> executeImagesStage(
            PptDeckPO deck,
            List<PptSlideDTO> slides,
            PptThemeDTO theme,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested) {

        OffsetDateTime now = OffsetDateTime.now();
        deck.setStage(PptStageEnum.IMAGES.getCode());
        deck.setUpdatedAt(now);
        pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                .eq(PptDeckPO::getId, deck.getId())
                .set(PptDeckPO::getStage, PptStageEnum.IMAGES.getCode())
                .set(PptDeckPO::getUpdatedAt, now));

        Map<String, PptImageProvider.ImageAsset> resolved = new ConcurrentHashMap<>();
        if (slides == null || slides.isEmpty()) {
            return resolved;
        }

        record ImageTask(PptSlideDTO slide, PptBlockDTO block, PptImageProvider.ImagePromptContext ctx, double widthPt, double heightPt) {
        }

        List<ImageTask> tasks = new ArrayList<>();
        ObjectStorageManager storageManager = storageManagerProvider.getIfAvailable();
        String bucket = properties.getMinio().getBucket();

        for (PptSlideDTO slide : slides) {
            if (slide == null || slide.getBlocks() == null) {
                continue;
            }
            Map<String, PptLayoutSolverManager.RectPt> rects = layoutSolver.solve(slide.getLayoutTree());
            List<String> slideContextPoints = collectSlideKeyPoints(slide);
            for (PptBlockDTO block : slide.getBlocks()) {
                if (block == null || !"image".equalsIgnoreCase(block.getType()) || block.getId() == null) {
                    continue;
                }
                String cacheKey = slide.getPageIndex() + ":" + block.getId();
                // 若已有持久化 MinIO 图片 URL，直接读回字节复用，不重复调生图接口
                if (block.getImageUrl() != null && !block.getImageUrl().isBlank()) {
                    Optional<PptImageProvider.ImageAsset> cached =
                            loadCachedMinioImage(storageManager, bucket, block.getImageUrl(), block.getImageCaption());
                    if (cached.isPresent()) {
                        resolved.put(cacheKey, cached.get());
                        continue;
                    }
                }
                if (imageProvider != null
                        && ((block.getImagePrompt() != null && !block.getImagePrompt().isBlank())
                                || (block.getImageCaption() != null && !block.getImageCaption().isBlank()))) {
                    PptLayoutSolverManager.RectPt r = rects.get(block.getId());
                    double w = r != null ? r.width() : 420.0;
                    double h = r != null ? r.height() : 260.0;
                    PptImageProvider.ImagePromptContext promptCtx = new PptImageProvider.ImagePromptContext(
                            deck.getTitle(),
                            slide.getTitle(),
                            slideContextPoints,
                            block.getImageCaption(),
                            block.getImagePrompt());
                    tasks.add(new ImageTask(slide, block, promptCtx, w, h));
                }
            }
        }

        if (tasks.isEmpty()) {
            return resolved;
        }

        if (eventMapper != null) {
            eventMapper.emitStatus(
                    com.mcc.webagent.common.enums.EventSourceEnum.PPT_MAKER,
                    "正在并发生成 " + tasks.size() + " 张主题配图素材…");
        }

        int imageConcurrency = Math.max(1, properties.getPpt().getImage().getConcurrency());
        Semaphore semaphore = new Semaphore(imageConcurrency);
        AtomicBoolean anyImagePersisted = new AtomicBoolean(false);
        int totalPages = slides.size();

        try (ExecutorService vte = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(tasks.size());
            for (ImageTask task : tasks) {
                futures.add(vte.submit(() -> {
                    if (isStopped(stopRequested)) {
                        return;
                    }
                    boolean acquired = false;
                    try {
                        semaphore.acquire();
                        acquired = true;
                        if (isStopped(stopRequested)) {
                            return;
                        }
                        Optional<PptImageProvider.ImageAsset> assetOpt = imageProvider.resolveImageBytes(
                                task.ctx(), theme, task.widthPt(), task.heightPt());
                        if (assetOpt.isEmpty()) {
                            return;
                        }
                        PptImageProvider.ImageAsset asset = assetOpt.get();
                        String cacheKey = task.slide().getPageIndex() + ":" + task.block().getId();
                        resolved.put(cacheKey, asset);

                        // 转存至 MinIO 带时间戳不可变对象键（避免浏览器 7 天强缓存覆盖同 URL 导致页面看不到重画新图）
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
                                task.block().setImageUrl("/api/files/view/" + objKey);
                                anyImagePersisted.set(true);
                                if (eventMapper != null) {
                                    emitSlideReadyFrame(
                                            eventMapper, deck, task.slide(), countCompletedSlides(slides), totalPages);
                                }
                            } catch (Exception uploadEx) {
                                logger.warn("PPT AI 配图转存 MinIO 失败（PPTX 内嵌不受影响）：key={}, err={}",
                                        objKey, uploadEx.getMessage());
                            }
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
                    logger.warn("并发配图任务执行异常（已降级矢量占位）：{}", e.getMessage());
                }
            }
        }

        if (anyImagePersisted.get()) {
            OffsetDateTime imgTs = OffsetDateTime.now();
            deck.setSlidesJson(slides);
            deck.setUpdatedAt(imgTs);
            pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                    .eq(PptDeckPO::getId, deck.getId())
                    .set(PptDeckPO::getSlidesJson, slides, JSONB_TYPE_HANDLER_MAPPING)
                    .set(PptDeckPO::getUpdatedAt, imgTs));
        }

        return resolved;
    }

    private Optional<PptImageProvider.ImageAsset> loadCachedMinioImage(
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
        try (java.io.InputStream in = storageManager.getObject(bucket, objectKey)) {
            if (in == null) {
                return Optional.empty();
            }
            byte[] bytes = in.readAllBytes();
            if (bytes.length == 0) {
                return Optional.empty();
            }
            String ct = objectKey.endsWith(".jpg") || objectKey.endsWith(".jpeg") ? "image/jpeg" : "image/png";
            return Optional.of(new PptImageProvider.ImageAsset(bytes, ct, caption));
        } catch (Exception e) {
            logger.debug("回读已缓存 PPT 配图失败，将重新生成：key={}, err={}", objectKey, e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 提取单页非图片区块的精炼要点（最多 4 条），作为 {@code qwen-image} 生图上下文背景，
     * 避免生图模型丢失当前页主题语义或画出空洞无关的线框图。
     */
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

    /**
     * 单页改稿后清理过期的 {@code imageUrl} 缓存：若图片块的 {@code imagePrompt}/{@code imageCaption} 发生变化，
     * 或用户指令明确要求重画/更换/补充配图，则置空旧 URL，触发 {@code executeImagesStage} 重新调用生图模型。
     */
    private static void clearStaleImageUrlsOnEdit(PptSlideDTO before, PptSlideDTO after, String instruction) {
        if (after == null || after.getBlocks() == null || after.getBlocks().isEmpty()) {
            return;
        }
        Map<String, PptBlockDTO> prevImages = new LinkedHashMap<>();
        if (before != null && before.getBlocks() != null) {
            for (PptBlockDTO b : before.getBlocks()) {
                if (b != null && b.getId() != null && "image".equalsIgnoreCase(b.getType())) {
                    prevImages.put(b.getId(), b);
                }
            }
        }
        String lowerInstr = instruction != null ? instruction.toLowerCase(Locale.ROOT) : "";
        boolean explicitImageRefresh = lowerInstr.contains("图")
                || lowerInstr.contains("配图")
                || lowerInstr.contains("插图")
                || lowerInstr.contains("视觉")
                || lowerInstr.contains("重画")
                || lowerInstr.contains("重新生成")
                || lowerInstr.contains("image");

        for (PptBlockDTO block : after.getBlocks()) {
            if (block == null || !"image".equalsIgnoreCase(block.getType())) {
                continue;
            }
            PptBlockDTO prev = block.getId() != null ? prevImages.get(block.getId()) : null;
            boolean promptChanged = prev == null
                    || !Objects.equals(safeTrim(prev.getImagePrompt()), safeTrim(block.getImagePrompt()))
                    || !Objects.equals(safeTrim(prev.getImageCaption()), safeTrim(block.getImageCaption()));
            if (explicitImageRefresh || promptChanged) {
                block.setImageUrl(null);
            }
        }
    }

    private static String safeTrim(String s) {
        return s == null ? "" : s.trim();
    }

    private static String truncateContext(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) {
            return s == null ? "" : s;
        }
        return s.substring(0, maxLen) + "…";
    }

    /**
     * Stage 4: RENDER（原生 POI 渲染回读 + 上传新版本键 + 原地更新唯一 artifact + 推轻量终态帧）。
     */
    protected void executeRenderStage(
            PptDeckPO deck,
            List<PptSlideDTO> slides,
            PptThemeDTO theme,
            Map<String, PptImageProvider.ImageAsset> resolvedImages,
            AgentEventMapper eventMapper) {

        OffsetDateTime stageTs = OffsetDateTime.now();
        deck.setStage(PptStageEnum.RENDER.getCode());
        deck.setUpdatedAt(stageTs);
        pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                .eq(PptDeckPO::getId, deck.getId())
                .set(PptDeckPO::getStage, PptStageEnum.RENDER.getCode())
                .set(PptDeckPO::getUpdatedAt, stageTs));

        renderUploadAndUpdateArtifact(deck, slides, theme, resolvedImages);

        if (eventMapper != null) {
            Map<String, Object> meta = new LinkedHashMap<>(8);
            meta.put("stage", "ready");
            meta.put("deckId", deck.getId());
            meta.put("status", PptDeckStatusEnum.READY.getCode());
            meta.put("themeId", deck.getThemeId());
            meta.put("revision", deck.getRevision());
            meta.put("slideCount", slides.size());
            eventMapper.emitArtifactUpdate(
                    deck.getArtifactId(),
                    ArtifactKindEnum.PPT,
                    ArtifactStatusEnum.READY,
                    deck.getTitle(),
                    null,
                    deck.getRevision(),
                    null,
                    buildDownloadUrl(deck.getArtifactId()),
                    meta);
        }
    }

    /**
     * 同步渲染原生 PPTX、上传 {@code ppt/{uid}/{deckId}/v{rev}.pptx}、原地更新唯一 {@code artifact} 行并置 Deck READY。
     */
    private void renderUploadAndUpdateArtifact(
            PptDeckPO deck,
            List<PptSlideDTO> slides,
            PptThemeDTO theme,
            Map<String, PptImageProvider.ImageAsset> resolvedImages) {

        PptxRenderManager.RenderResult renderResult =
                renderManager.renderAndVerify(deck.getTitle(), slides, theme, resolvedImages);
        if (!renderResult.report().isPassed()) {
            throw new IllegalStateException(
                    "PPTX 回读质检未通过：" + String.join("; ", renderResult.report().getWarnings()));
        }

        ObjectStorageManager storageManager = storageManagerProvider.getIfAvailable();
        if (storageManager == null) {
            throw BusinessException.of(ErrorCodeEnum.STORAGE_UNAVAILABLE);
        }

        int nextRev = nextRevision(deck);
        String bucket = properties.getMinio().getBucket();
        String objectKey = "ppt/" + deck.getUserId() + "/" + deck.getId() + "/v" + nextRev + ".pptx";
        byte[] bytes = renderResult.pptxBytes();
        storageManager.ensureBucket(bucket);
        storageManager.putBytes(bucket, objectKey, bytes, PPTX_CONTENT_TYPE);
        String sha256 = sha256Hex(bytes);

        Map<String, Object> artifactMeta = new LinkedHashMap<>(8);
        artifactMeta.put("deckId", deck.getId());
        artifactMeta.put("revision", nextRev);
        artifactMeta.put("slideCount", slides.size());
        artifactMeta.put("themeId", deck.getThemeId());
        artifactMeta.put("stage", "ready");

        artifactMapper.update(null, new LambdaUpdateWrapper<ArtifactPO>()
                .eq(ArtifactPO::getId, deck.getArtifactId())
                .set(ArtifactPO::getStatus, ArtifactStatusEnum.READY.getDbCode())
                .set(ArtifactPO::getTitle, deck.getTitle())
                .set(ArtifactPO::getBucket, bucket)
                .set(ArtifactPO::getObjectKey, objectKey)
                .set(ArtifactPO::getFilename, buildPptxFilename(deck.getTitle()))
                .set(ArtifactPO::getContentType, PPTX_CONTENT_TYPE)
                .set(ArtifactPO::getSizeBytes, (long) bytes.length)
                .set(ArtifactPO::getSha256, sha256)
                .set(ArtifactPO::getMeta, artifactMeta, JSONB_TYPE_HANDLER_MAPPING));

        OffsetDateTime now = OffsetDateTime.now();
        deck.setStatus(PptDeckStatusEnum.READY.getCode());
        deck.setStage(PptStageEnum.RENDER.getCode());
        deck.setErrorMsg(null);
        deck.setSlidesJson(slides);
        deck.setRevision(nextRev);
        deck.setUpdatedAt(now);

        pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                .eq(PptDeckPO::getId, deck.getId())
                .set(PptDeckPO::getStatus, PptDeckStatusEnum.READY.getCode())
                .set(PptDeckPO::getStage, PptStageEnum.RENDER.getCode())
                .set(PptDeckPO::getErrorMsg, null)
                .set(PptDeckPO::getThemeId, deck.getThemeId())
                .set(PptDeckPO::getSlidesJson, slides, JSONB_TYPE_HANDLER_MAPPING)
                .set(PptDeckPO::getRevision, nextRev)
                .set(PptDeckPO::getUpdatedAt, now));
    }

    // ==================== 模型流式调用与单页自纠/降级 ====================

    /**
     * 通过 AgentScope {@link Model#stream} 流式聚合结构化 JSON 输出，并线程安全累加 {@link ChatUsage}。
     */
    protected String invokeStructuredModel(
            ModelSlotEnum preferredSlot,
            String systemPrompt,
            String userPrompt,
            AgentEventMapper eventMapper) {

        ModelSlotEnum effectiveSlot = modelFactory.hasSlot(preferredSlot) ? preferredSlot : ModelSlotEnum.CHAT;
        Model model = modelFactory.getModel(effectiveSlot);

        List<Msg> messages = List.of(
                Msg.builder().role(MsgRole.SYSTEM).textContent(systemPrompt).build(),
                Msg.builder().role(MsgRole.USER).textContent(userPrompt).build());
        GenerateOptions options = GenerateOptions.builder()
                .temperature(0.4)
                .build();

        StringBuilder sb = new StringBuilder(1024);
        AtomicReference<ChatUsage> latestUsage = new AtomicReference<>();

        model.stream(messages, Collections.emptyList(), options)
                .doOnNext(resp -> {
                    if (resp == null) {
                        return;
                    }
                    if (resp.getContent() != null) {
                        for (ContentBlock cb : resp.getContent()) {
                            if (cb instanceof TextBlock tb && tb.getText() != null) {
                                sb.append(tb.getText());
                            }
                        }
                    }
                    if (resp.getUsage() != null) {
                        latestUsage.set(resp.getUsage());
                    }
                })
                .blockLast();

        ChatUsage usage = latestUsage.get();
        if (eventMapper != null && usage != null) {
            eventMapper.usageAccumulator().add(effectiveSlot, usage.getInputTokens(), usage.getOutputTokens());
        }
        return sb.toString();
    }

    private PptSlideDTO generateSingleSlideWithRepair(
            PptDeckPO deck,
            PptOutlineDTO.SlideOutlineItem item,
            PptThemeDTO theme,
            String instruction,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested) {

        int maxRepairs = Math.max(0, properties.getPpt().getMaxSlideRepairAttempts());
        String sysPrompt = buildSlideSystemPrompt();
        String userPrompt = buildSlideUserPrompt(deck, item, theme, instruction);

        String lastRaw = null;
        List<String> lastIssues = Collections.emptyList();

        for (int attempt = 0; attempt <= maxRepairs; attempt++) {
            if (isStopped(stopRequested)) {
                return null;
            }
            try {
                String prompt = attempt == 0
                        ? userPrompt
                        : buildSlideRepairPrompt(item, lastRaw, lastIssues);
                lastRaw = invokeStructuredModel(ModelSlotEnum.PPT, sysPrompt, prompt, eventMapper);
                PptSlideDTO slide = normalizer.parseAndNormalizeSlide(lastRaw, item.getPageIndex());
                lastIssues = layoutSolver.checkOverflow(slide);
                if (lastIssues.isEmpty()) {
                    slide.setStatus(PptSlideStatusEnum.READY.getCode());
                    return slide;
                }
            } catch (Exception e) {
                lastIssues = List.of("JSON 解析失败：" + e.getMessage());
            }
        }

        logger.warn("第 {} 页经 {} 轮自纠仍未通过质检，自动降级为 FALLBACK 安全版式：{}",
                item.getPageIndex(), maxRepairs, lastIssues);
        return normalizer.buildFallbackSlide(item.getPageIndex(), item.getTitle(), item.getKeyPoints());
    }

    private PptSlideDTO rewriteSingleSlideWithRepair(
            PptDeckPO deck,
            PptSlideDTO existingSlide,
            PptOutlineDTO.SlideOutlineItem outlineItem,
            PptThemeDTO theme,
            String instruction,
            AgentEventMapper eventMapper) {

        int maxRepairs = Math.max(0, properties.getPpt().getMaxSlideRepairAttempts());
        String sysPrompt = buildSlideSystemPrompt();
        String existingJson;
        try {
            existingJson = jackson2.writeValueAsString(existingSlide);
        } catch (Exception e) {
            existingJson = "{}";
        }
        String basePrompt = "请根据用户修改意见重写第 " + existingSlide.getPageIndex() + " 页幻灯片，输出合法 JSON。\n"
                + "当前页面 JSON：\n" + existingJson + "\n"
                + "修改指令：" + (instruction != null ? instruction : "优化排版与表达") + "\n"
                + "当前主题：" + theme.getName() + "（" + theme.getId() + "）\n"
                + formatSourceContext(deck.getSourceSummary(), outlineItem != null ? outlineItem.getSourceRefs() : null);

        String lastRaw = null;
        List<String> lastIssues = Collections.emptyList();
        for (int attempt = 0; attempt <= maxRepairs; attempt++) {
            try {
                String prompt = attempt == 0
                        ? basePrompt
                        : buildSlideRepairPrompt(outlineItem, lastRaw, lastIssues);
                lastRaw = invokeStructuredModel(ModelSlotEnum.PPT, sysPrompt, prompt, eventMapper);
                PptSlideDTO slide = normalizer.parseAndNormalizeSlide(lastRaw, existingSlide.getPageIndex());
                lastIssues = layoutSolver.checkOverflow(slide);
                if (lastIssues.isEmpty()) {
                    clearStaleImageUrlsOnEdit(existingSlide, slide, instruction);
                    slide.setStatus(PptSlideStatusEnum.READY.getCode());
                    return slide;
                }
            } catch (Exception e) {
                lastIssues = List.of("JSON 解析失败：" + e.getMessage());
            }
        }
        List<String> fallbackPoints = outlineItem != null ? outlineItem.getKeyPoints() : List.of();
        return normalizer.buildFallbackSlide(existingSlide.getPageIndex(), existingSlide.getTitle(), fallbackPoints);
    }

    // ==================== 辅助方法 ====================

    private void assertMutableForCanvas(PptDeckPO deck, Integer expectedRevision) {
        if (turnPersistenceManager.hasActiveTurn(deck.getConversationId())
                || PptDeckStatusEnum.RUNNING.matches(deck.getStatus())) {
            throw BusinessException.of(ErrorCodeEnum.TURN_ACTIVE_CONFLICT, "当前会话正在执行生成任务，请等待完成后再编辑");
        }
        if (expectedRevision != null && !Objects.equals(expectedRevision, deck.getRevision())) {
            throw BusinessException.conflict(
                    ErrorCodeEnum.RESOURCE_CONFLICT,
                    "演示文稿版本已更新（当前 revision=" + deck.getRevision() + "），请刷新后重试");
        }
    }

    private PptDeckPO findByConversationId(Long conversationId) {
        return pptDeckMapper.selectOne(new LambdaQueryWrapper<PptDeckPO>()
                .eq(PptDeckPO::getConversationId, conversationId)
                .last("LIMIT 1"));
    }

    private PptDeckPO requireOwnedDeckByConversation(Long userId, Long conversationId) {
        PptDeckPO deck = findByConversationId(conversationId);
        if (deck == null) {
            throw BusinessException.notFound("当前会话尚未创建 PPT 演示文稿");
        }
        if (!Objects.equals(userId, deck.getUserId())) {
            throw BusinessException.forbidden("无权操作该演示文稿");
        }
        return deck;
    }

    private PptDeckPO requireOwnedDeckById(Long userId, Long deckId) {
        if (deckId == null || deckId <= 0L) {
            throw BusinessException.badRequest("演示文稿 ID 非法");
        }
        PptDeckPO deck = pptDeckMapper.selectById(deckId);
        if (deck == null) {
            throw BusinessException.notFound("演示文稿不存在：" + deckId);
        }
        if (!Objects.equals(userId, deck.getUserId())) {
            throw BusinessException.forbidden("无权操作该演示文稿");
        }
        return deck;
    }

    private void ensureStableArtifact(PptDeckPO deck, Long turnId) {
        if (deck.getArtifactId() != null) {
            return;
        }
        ArtifactPO artifact = createInitialPptArtifact(
                deck.getUserId(), deck.getConversationId(), turnId, deck.getTitle(), OffsetDateTime.now());
        deck.setArtifactId(artifact.getId());
        pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                .eq(PptDeckPO::getId, deck.getId())
                .set(PptDeckPO::getArtifactId, artifact.getId()));
    }

    private ArtifactPO createInitialPptArtifact(
            Long userId, Long conversationId, Long turnId, String title, OffsetDateTime now) {
        ArtifactPO artifact = new ArtifactPO();
        artifact.setUserId(userId);
        artifact.setConversationId(conversationId);
        artifact.setTurnId(turnId);
        artifact.setKind(ArtifactKindEnum.PPT_FILE.getCode());
        artifact.setStatus(ArtifactStatusEnum.GENERATING.getDbCode());
        artifact.setTitle(title);
        artifact.setFilename(buildPptxFilename(title));
        artifact.setContentType(PPTX_CONTENT_TYPE);
        artifact.setMeta(new LinkedHashMap<>(Map.of("stage", "outline")));
        artifact.setCreatedAt(now);
        artifactMapper.insert(artifact);
        return artifact;
    }

    private void updateArtifactOutlineMeta(PptDeckPO deck) {
        if (deck.getArtifactId() == null) {
            return;
        }
        Map<String, Object> meta = new LinkedHashMap<>(4);
        meta.put("deckId", deck.getId());
        meta.put("stage", "outline");
        meta.put("themeId", deck.getThemeId());
        meta.put("revision", deck.getRevision());
        artifactMapper.update(null, new LambdaUpdateWrapper<ArtifactPO>()
                .eq(ArtifactPO::getId, deck.getArtifactId())
                .set(ArtifactPO::getTitle, deck.getTitle())
                .set(ArtifactPO::getMeta, meta, JSONB_TYPE_HANDLER_MAPPING));
    }

    private void markDeckFailed(PptDeckPO deck, Exception ex, AgentEventMapper eventMapper) {
        String safeMsg = safeErrorMsg(ex);
        OffsetDateTime now = OffsetDateTime.now();
        deck.setStatus(PptDeckStatusEnum.FAILED.getCode());
        deck.setErrorMsg(safeMsg);
        deck.setUpdatedAt(now);
        pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                .eq(PptDeckPO::getId, deck.getId())
                .set(PptDeckPO::getStatus, PptDeckStatusEnum.FAILED.getCode())
                .set(PptDeckPO::getErrorMsg, safeMsg)
                .set(PptDeckPO::getUpdatedAt, now));
        if (deck.getArtifactId() != null) {
            artifactMapper.update(null, new LambdaUpdateWrapper<ArtifactPO>()
                    .eq(ArtifactPO::getId, deck.getArtifactId())
                    .set(ArtifactPO::getStatus, ArtifactStatusEnum.FAILED.getDbCode()));
        }
        if (eventMapper != null) {
            Map<String, Object> meta = new LinkedHashMap<>(8);
            meta.put("stage", "failed");
            meta.put("deckId", deck.getId());
            meta.put("status", PptDeckStatusEnum.FAILED.getCode());
            meta.put("errorMsg", safeMsg);
            eventMapper.emitArtifactUpdate(
                    deck.getArtifactId(), ArtifactKindEnum.PPT, ArtifactStatusEnum.FAILED,
                    deck.getTitle(), null, deck.getRevision(), null, null, meta);
        }
    }

    private void emitOutlineFrame(AgentEventMapper eventMapper, PptDeckPO deck) {
        Map<String, Object> meta = new LinkedHashMap<>(8);
        meta.put("stage", "outline");
        meta.put("deckId", deck.getId());
        meta.put("status", deck.getStatus());
        meta.put("themeId", deck.getThemeId());
        meta.put("revision", deck.getRevision());
        meta.put("outline", deck.getOutlineJson());
        eventMapper.emitArtifactUpdate(
                deck.getArtifactId(),
                ArtifactKindEnum.PPT,
                ArtifactStatusEnum.GENERATING,
                deck.getTitle(),
                null,
                deck.getRevision(),
                null,
                null,
                meta);
    }

    private void emitSlideReadyFrame(
            AgentEventMapper eventMapper, PptDeckPO deck, PptSlideDTO slide, int readyPages, int totalPages) {
        Map<String, Object> meta = new LinkedHashMap<>(8);
        meta.put("stage", "slide_ready");
        meta.put("deckId", deck.getId());
        meta.put("status", PptDeckStatusEnum.RUNNING.getCode());
        meta.put("themeId", deck.getThemeId());
        meta.put("readyPages", readyPages);
        meta.put("totalPages", totalPages);
        meta.put("slide", slide);
        eventMapper.emitArtifactUpdate(
                deck.getArtifactId(),
                ArtifactKindEnum.PPT,
                ArtifactStatusEnum.GENERATING,
                deck.getTitle(),
                null,
                deck.getRevision(),
                null,
                null,
                meta);
    }

    private PptDeckVO toDeckVO(PptDeckPO deck) {
        PptDeckVO vo = new PptDeckVO();
        vo.setId(deck.getId());
        vo.setConversationId(deck.getConversationId());
        vo.setArtifactId(deck.getArtifactId());
        vo.setTitle(deck.getTitle());
        vo.setThemeId(deck.getThemeId());
        vo.setStatus(deck.getStatus());
        vo.setStage(deck.getStage());
        vo.setErrorMsg(deck.getErrorMsg());
        vo.setRevision(deck.getRevision());
        vo.setOutline(deck.getOutlineJson());
        vo.setSlides(deck.getSlidesJson() != null ? deck.getSlidesJson() : Collections.emptyList());
        vo.setDownloadUrl(PptDeckStatusEnum.READY.matches(deck.getStatus()) && deck.getArtifactId() != null
                ? buildDownloadUrl(deck.getArtifactId())
                : null);
        vo.setUpdatedAt(deck.getUpdatedAt());
        return vo;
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

    private static int countCompletedSlides(List<PptSlideDTO> slides) {
        int count = 0;
        for (PptSlideDTO s : slides) {
            if (s != null && (PptSlideStatusEnum.READY.matches(s.getStatus())
                    || PptSlideStatusEnum.FALLBACK.matches(s.getStatus()))) {
                count++;
            }
        }
        return count;
    }

    private static boolean hasRenderedOrGeneratedSlides(PptDeckPO deck) {
        return deck.getSlidesJson() != null
                && !deck.getSlidesJson().isEmpty()
                && !PptDeckStatusEnum.OUTLINE_DRAFT.matches(deck.getStatus());
    }

    private static int findSlideListIndex(List<PptSlideDTO> slides, int pageIndex) {
        for (int i = 0; i < slides.size(); i++) {
            if (slides.get(i) != null && slides.get(i).getPageIndex() == pageIndex) {
                return i;
            }
        }
        return -1;
    }

    private static PptOutlineDTO.SlideOutlineItem findOutlineItem(PptOutlineDTO outline, int pageIndex) {
        if (outline == null || outline.getSlides() == null) {
            return null;
        }
        for (PptOutlineDTO.SlideOutlineItem item : outline.getSlides()) {
            if (item != null && item.getPageIndex() == pageIndex) {
                return item;
            }
        }
        return null;
    }

    private static int nextRevision(PptDeckPO deck) {
        return (deck.getRevision() != null ? deck.getRevision() : 0) + 1;
    }

    private static boolean isStopped(AtomicBoolean stopRequested) {
        return stopRequested != null && stopRequested.get();
    }

    private static String buildDownloadUrl(Long artifactId) {
        return artifactId != null ? "/api/artifacts/" + artifactId + "/download" : null;
    }

    private static String buildPptxFilename(String title) {
        String base = (title == null || title.isBlank()) ? "presentation" : title.trim();
        base = base.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (base.length() > 64) {
            base = base.substring(0, 64);
        }
        return base + ".pptx";
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (Exception e) {
            return "";
        }
    }

    private static String safeErrorMsg(Throwable ex) {
        String msg = ex != null && ex.getMessage() != null ? ex.getMessage() : "Unknown PPT generation error";
        return msg.length() > MAX_ERROR_MSG_LENGTH ? msg.substring(0, MAX_ERROR_MSG_LENGTH) : msg;
    }

    private String buildOutlineSystemPrompt() {
        return """
                你是一名资深商业演示与信息架构专家。请严格只输出一个合法 JSON 对象（不要输出额外解释），格式如下：
                {
                  "title": "演示文稿总标题",
                  "subtitle": "副标题",
                  "audience": "目标听众",
                  "tone": "表达基调",
                  "slides": [
                    {
                      "pageIndex": 1,
                      "title": "本页标题",
                      "layoutHint": "cover|single-bullets|two-column|three-column|kpi-row-body|chart-left-insights|table-full|image-right|timeline|summary-callout",
                      "keyPoints": ["精炼要点1", "精炼要点2", "精炼要点3"],
                      "visualHint": "图表/表格/配图建议",
                      "sourceRefs": ["S1:1"]
                    }
                  ]
                }
                规则：每页要点控制在 2~4 条，结构清晰、层次递进，首尾页完整。
                """;
    }

    private String buildOutlineUserPrompt(
            String topic, int targetSlides, PptThemeDTO theme, List<PptSourceSectionDTO> sections) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("主题与需求：").append(topic).append('\n');
        sb.append("建议页数：").append(targetSlides).append(" 页\n");
        sb.append("视觉主题：").append(theme.getName()).append("（").append(theme.getDescription()).append("）\n");
        sb.append("可选版式提示：\n").append(catalogManager.buildPresetSummaryForPrompt());
        if (sections != null && !sections.isEmpty()) {
            sb.append("\n参考文档摘要（请在对应页的 sourceRefs 中引用编号）：\n");
            for (PptSourceSectionDTO s : sections) {
                sb.append("[").append(s.getSectionRef()).append("] ").append(s.getHeading())
                        .append("：").append(s.getContent()).append('\n');
            }
        }
        return sb.toString();
    }

    private String buildSlideSystemPrompt() {
        return """
                你是一名专业 PPT 内容与 Flex 视觉排版工程师。请严格只输出一个合法 JSON 对象（禁止输出解释文字），格式如下：
                {
                  "pageIndex": 1,
                  "title": "页面主标题",
                  "speakerNotes": "讲者口播备注（2-3句话）",
                  "layoutTree": {
                    "type": "row|column|block",
                    "gapPt": 16,
                    "ratios": [1.0, 1.0],
                    "children": [{"type": "block", "blockId": "b1"}, {"type": "block", "blockId": "b2"}]
                  },
                  "blocks": [
                    {"id": "b1", "type": "text|bullets|kpi|table|chart|image|callout|timeline", "title": "块标题", "text": "...", "items": ["..."], "kpiValue": "42%", "kpiLabel": "同比增长", "kpiNote": "说明", "headers": ["列1","列2"], "rows": [["值1","值2"]], "chartType": "bar|column|line|pie", "chartTitle": "图表标题", "categories": ["Q1","Q2"], "series": [{"name":"系列1","values":[10,20]}], "imagePrompt": "画面描述", "imageCaption": "图注"}
                  ]
                }
                严格排版规则：
                1. layoutTree 最大嵌套深度 <= 3，所有叶子 blockId 必须与 blocks[].id 精确对应。
                2. 控制文字密度防止溢出：单页总字数 <= 220 字，单个 bullets 块 <= 5 条，每条 <= 32 字。
                3. 仅在有真实数据对比时使用 chart（chartType 仅限 bar/column/line/pie）或 table。
                4. 当包含 image 块时，imagePrompt 必须写 55~95 字的高完成度中文视觉美术指令：
                   - 严禁出现“细线框 / 极细线条 / 空框 / 缩略图 / 大面积留白 / 无任何文字 / 无多余装饰”等简陋线框描述！
                   - 若是架构/原理/内存分区/流程图：明确描述「现代商业信息图风格、饱和协调的实色圆角卡片模块、精致矢量图标、清晰彩色流向箭头」，并逐一列出图中每个核心模块要标注的准确简体中文名称。
                   - 若是封面/愿景/概念插画：明确描述「高级 2.5D 等距立体插画或精致玻璃拟态/杂志商业插画、具体主体元素、饱满构图与柔和棚拍光影层次」。
                """;
    }

    private String buildSlideUserPrompt(
            PptDeckPO deck, PptOutlineDTO.SlideOutlineItem item, PptThemeDTO theme, String instruction) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("演示文稿总标题：").append(deck.getTitle()).append('\n');
        sb.append("当前页码：第 ").append(item.getPageIndex()).append(" 页\n");
        sb.append("本页标题：").append(item.getTitle()).append('\n');
        if (item.getLayoutHint() != null && !item.getLayoutHint().isBlank()) {
            sb.append("推荐版式：").append(item.getLayoutHint()).append('\n');
        }
        if (item.getVisualHint() != null && !item.getVisualHint().isBlank()) {
            sb.append("视觉建议：").append(item.getVisualHint()).append('\n');
        }
        if (item.getKeyPoints() != null && !item.getKeyPoints().isEmpty()) {
            sb.append("核心要点：").append(String.join("；", item.getKeyPoints())).append('\n');
        }
        if (instruction != null && !instruction.isBlank()) {
            sb.append("用户补充要求：").append(instruction).append('\n');
        }
        sb.append("主题风格：").append(theme.getName()).append('\n');
        sb.append(formatSourceContext(deck.getSourceSummary(), item.getSourceRefs()));
        return sb.toString();
    }

    private String buildSlideRepairPrompt(
            PptOutlineDTO.SlideOutlineItem item, String previousRaw, List<String> issues) {
        return "上一版第 " + (item != null ? item.getPageIndex() : 1) + " 页 JSON 存在以下质检问题，请精简文案、减少条目并重新输出合法 JSON：\n"
                + String.join("\n", issues) + "\n\n上一版输出：\n" + (previousRaw != null ? previousRaw : "");
    }

    private static String formatSourceContext(List<PptSourceSectionDTO> allSections, List<String> refs) {
        if (allSections == null || allSections.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("\n参考资料摘录：\n");
        int included = 0;
        for (PptSourceSectionDTO sec : allSections) {
            boolean matches = refs == null || refs.isEmpty() || refs.contains(sec.getSectionRef());
            if (matches) {
                sb.append("[").append(sec.getSectionRef()).append("] ").append(sec.getHeading())
                        .append("：").append(sec.getContent()).append('\n');
                included++;
                if (included >= 6) {
                    break;
                }
            }
        }
        return included > 0 ? sb.toString() : "";
    }
}
