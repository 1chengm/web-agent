package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import com.mcc.webagent.common.enums.PptStageEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.DocumentTextExtractor;
import com.mcc.webagent.common.util.PptThemeCatalog;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.mapper.PptDeckMapper;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptSourceSectionDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.model.param.ArtifactUpdateParam;
import com.mcc.webagent.model.po.ArtifactPO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.model.vo.PptDeckVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * PPT 演示文稿领域聚合管理器（{@code ppt_deck} / {@code artifact} / 参考文档摄取）：
 * <p>严格遵守单向分层边界：零 {@code agent.*} 包依赖，统一聚合数据库读写、归属校验、
 * 上传参考文档 MinIO 拉取与切片、状态检查点落库与 VO 转换，SSE 推帧由上层调用 {@code PptEventEmitter} 完成。</p>
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
@RequiredArgsConstructor
public class PptDeckManager {

    public static final String PPTX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.presentationml.presentation";
    private static final int MAX_ERROR_MSG_LENGTH = 500;
    private static final int LOCK_STRIPES = 64;
    private static final String DEFAULT_THEME_FALLBACK = "editorial";

    private final PptDeckMapper pptDeckMapper;
    private final ArtifactManager artifactManager;
    private final ObjectStorageManager storageManager;
    private final WebAgentProperties properties;
    private final ReentrantLock[] deckEditLockStripes = createLockStripes();

    public PptDeckPO findByConversationId(Long conversationId) {
        if (conversationId == null || conversationId <= 0L) {
            return null;
        }
        return pptDeckMapper.selectOne(buildDeckQueryWrapper(conversationId, null, null, 1));
    }

    public PptDeckPO findByArtifactId(Long artifactId) {
        if (artifactId == null || artifactId <= 0L) {
            return null;
        }
        return pptDeckMapper.selectOne(buildDeckQueryWrapper(null, artifactId, null, 1));
    }

    public PptDeckPO insertDeck(PptDeckPO deck) {
        pptDeckMapper.insert(deck);
        return deck;
    }

    public void updateArtifactId(Long deckId, Long artifactId) {
        PptDeckPO patch = new PptDeckPO();
        patch.setArtifactId(artifactId);
        updateDeckById(deckId, patch, false);
    }

    /**
     * 启动自愈：将进程重启前滞留 {@code RUNNING} 的演示文稿按已落盘进度收敛为 {@code PAUSED} / {@code OUTLINE_DRAFT} / {@code FAILED}。
     */
    public int reconcileOrphanRunningDecks(String restartErrorCode) {
        List<PptDeckPO> runningDecks = pptDeckMapper.selectList(
                buildDeckQueryWrapper(null, null, PptDeckStatusEnum.RUNNING.getCode(), null));
        if (runningDecks == null || runningDecks.isEmpty()) {
            return 0;
        }
        OffsetDateTime now = OffsetDateTime.now();
        for (PptDeckPO deck : runningDecks) {
            boolean hasSlides = hasGeneratedSlides(deck.getSlidesJson());
            boolean hasOutline = deck.getOutlineJson() != null
                    && deck.getOutlineJson().getSlides() != null
                    && !deck.getOutlineJson().getSlides().isEmpty();
            PptDeckStatusEnum nextStatus = hasSlides
                    ? PptDeckStatusEnum.PAUSED
                    : (hasOutline ? PptDeckStatusEnum.OUTLINE_DRAFT : PptDeckStatusEnum.FAILED);
            PptDeckPO patch = new PptDeckPO();
            patch.setStatus(nextStatus.getCode());
            patch.setErrorMsg(nextStatus == PptDeckStatusEnum.FAILED ? restartErrorCode : null);
            patch.setUpdatedAt(now);
            pptDeckMapper.update(patch, Wrappers.<PptDeckPO>lambdaUpdate()
                    .eq(PptDeckPO::getId, deck.getId())
                    .eq(PptDeckPO::getStatus, PptDeckStatusEnum.RUNNING.getCode())
                    .set(nextStatus != PptDeckStatusEnum.FAILED, PptDeckPO::getErrorMsg, null));
        }
        return runningDecks.size();
    }

    public PptDeckPO findOwnedDeckByConversation(Long userId, Long conversationId) {
        PptDeckPO deck = findByConversationId(conversationId);
        if (deck == null) {
            throw BusinessException.notFound("当前会话尚未创建 PPT 演示文稿");
        }
        if (!Objects.equals(userId, deck.getUserId())) {
            throw BusinessException.forbidden("无权操作该演示文稿");
        }
        return deck;
    }

    public PptDeckPO findOwnedDeckById(Long userId, Long deckId) {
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

    public PptDeckPO findOwnedDeckByArtifactId(Long userId, Long artifactId) {
        if (artifactId == null || artifactId <= 0L) {
            throw BusinessException.badRequest("产物 ID 非法");
        }
        PptDeckPO deck = findByArtifactId(artifactId);
        if (deck == null) {
            throw BusinessException.notFound("未找到关联的 PPT 演示文稿：" + artifactId);
        }
        if (!Objects.equals(userId, deck.getUserId())) {
            throw BusinessException.forbidden("无权访问该演示文稿");
        }
        return deck;
    }

    /**
     * 校验上传文档附件归属（用户 + UPLOAD 类型 + 会话隔离），从 MinIO 读取字节并委托
     * {@link DocumentTextExtractor} 提取结构化引用段落。
     */
    public List<PptSourceSectionDTO> ingestSourceAttachments(
            Long userId, Long conversationId, List<Long> attachmentIds) {
        if (attachmentIds == null || attachmentIds.isEmpty()) {
            return Collections.emptyList();
        }

        List<PptSourceSectionDTO> allSections = new ArrayList<>();
        int sourceIndex = 0;
        for (Long artifactId : attachmentIds) {
            if (artifactId == null || artifactId <= 0L) {
                continue;
            }
            ArtifactPO artifact = findOwnedUploadArtifact(userId, conversationId, artifactId);
            sourceIndex++;

            String bucket = (artifact.getBucket() != null && !artifact.getBucket().isBlank())
                    ? artifact.getBucket()
                    : properties.getMinio().getBucket();
            byte[] bytes = readArtifactBytes(storageManager, bucket, artifact.getObjectKey());
            String filename = artifact.getFilename() != null ? artifact.getFilename() : "document.txt";
            List<PptSourceSectionDTO> parsed = DocumentTextExtractor.extractSections(
                    artifactId, sourceIndex, filename, bytes);
            for (PptSourceSectionDTO sec : parsed) {
                if (allSections.size() >= DocumentTextExtractor.MAX_TOTAL_SECTIONS) {
                    return allSections;
                }
                allSections.add(sec);
            }
        }
        return allSections;
    }

    private ArtifactPO findOwnedUploadArtifact(Long userId, Long conversationId, Long artifactId) {
        ArtifactPO artifact = artifactManager.findById(artifactId);
        if (artifact == null) {
            throw BusinessException.notFound("参考文档附件不存在：" + artifactId);
        }
        if (!Objects.equals(userId, artifact.getUserId())) {
            throw BusinessException.forbidden("无权访问他人上传的参考文档：" + artifactId);
        }
        if (!ArtifactKindEnum.UPLOAD.getCode().equals(artifact.getKind())) {
            throw BusinessException.forbidden("仅支持引用用户上传文档附件：" + artifactId);
        }
        if (artifact.getConversationId() != null
                && conversationId != null
                && !Objects.equals(artifact.getConversationId(), conversationId)) {
            throw BusinessException.forbidden("该附件已绑定其他会话，禁止跨会话引用：" + artifactId);
        }
        return artifact;
    }

    private static byte[] readArtifactBytes(ObjectStorageManager storage, String bucket, String objectKey) {
        try (InputStream in = storage.getObject(bucket, objectKey)) {
            return in.readAllBytes();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw BusinessException.of(ErrorCodeEnum.THIRD_PARTY_ERROR, "读取参考文档失败：" + e.getMessage(), e);
        }
    }

    public void ensureStableArtifact(PptDeckPO deck, Long turnId) {
        if (deck.getArtifactId() != null) {
            return;
        }
        ArtifactPO artifact = createInitialPptArtifact(
                deck.getUserId(), deck.getConversationId(), turnId, deck.getTitle());
        deck.setArtifactId(artifact.getId());
        updateArtifactId(deck.getId(), artifact.getId());
    }

    public ArtifactPO createInitialPptArtifact(
            Long userId, Long conversationId, Long turnId, String title) {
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
        return artifactManager.insert(artifact);
    }

    /**
     * Upsert 同会话的大纲草稿并同步稳定 {@code artifact} 元数据。
     */
    public PptDeckPO upsertOutlineDeck(
            Long userId,
            Long conversationId,
            Long turnId,
            PptDeckPO existing,
            PptOutlineDTO outline,
            String themeId,
            List<PptSourceSectionDTO> sections) {

        OffsetDateTime now = OffsetDateTime.now();
        List<PptSourceSectionDTO> safeSections = sections != null ? sections : Collections.emptyList();

        if (existing != null) {
            ensureStableArtifact(existing, turnId);
            int nextRev = nextRevision(existing);
            List<PptSourceSectionDTO> effectiveSources = !safeSections.isEmpty()
                    ? safeSections
                    : (existing.getSourceSummary() != null ? existing.getSourceSummary() : Collections.emptyList());

            existing.setTitle(outline.getTitle());
            existing.setThemeId(themeId);
            existing.setStatus(PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
            existing.setStage(PptStageEnum.OUTLINE.getCode());
            existing.setErrorMsg(null);
            existing.setOutlineJson(outline);
            existing.setSlidesJson(Collections.emptyList());
            existing.setSourceSummary(effectiveSources);
            existing.setRevision(nextRev);
            existing.setUpdatedAt(now);

            PptDeckPO patch = new PptDeckPO();
            patch.setArtifactId(existing.getArtifactId());
            patch.setTitle(existing.getTitle());
            patch.setThemeId(existing.getThemeId());
            patch.setStatus(existing.getStatus());
            patch.setStage(existing.getStage());
            patch.setOutlineJson(outline);
            patch.setSlidesJson(Collections.emptyList());
            patch.setSourceSummary(effectiveSources);
            patch.setRevision(nextRev);
            patch.setUpdatedAt(now);

            updateDeckById(existing.getId(), patch, true);

            updateArtifactOutlineMeta(existing);
            return existing;
        }

        ArtifactPO artifact = createInitialPptArtifact(userId, conversationId, turnId, outline.getTitle());
        PptDeckPO created = new PptDeckPO();
        created.setUserId(userId);
        created.setConversationId(conversationId);
        created.setArtifactId(artifact.getId());
        created.setTitle(outline.getTitle());
        created.setThemeId(themeId);
        created.setStatus(PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
        created.setStage(PptStageEnum.OUTLINE.getCode());
        created.setErrorMsg(null);
        created.setOutlineJson(outline);
        created.setSlidesJson(Collections.emptyList());
        created.setSourceSummary(safeSections);
        created.setRevision(1);
        created.setCreatedAt(now);
        created.setUpdatedAt(now);
        pptDeckMapper.insert(created);

        updateArtifactOutlineMeta(created);
        return created;
    }

    public void updateArtifactOutlineMeta(PptDeckPO deck) {
        if (deck.getArtifactId() == null) {
            return;
        }
        Map<String, Object> meta = new LinkedHashMap<>(4);
        meta.put("deckId", deck.getId());
        meta.put("stage", "outline");
        meta.put("themeId", deck.getThemeId());
        meta.put("revision", deck.getRevision());
        artifactManager.update(ArtifactUpdateParam.builder()
                .id(deck.getArtifactId())
                .title(deck.getTitle())
                .meta(meta)
                .build());
    }

    public void updateOutlineOnly(PptDeckPO deck, String nextTitle, String nextThemeId, PptOutlineDTO outline) {
        int nextRev = nextRevision(deck);
        OffsetDateTime now = OffsetDateTime.now();
        deck.setTitle(nextTitle);
        deck.setThemeId(nextThemeId);
        deck.setOutlineJson(outline);
        deck.setRevision(nextRev);
        deck.setUpdatedAt(now);

        PptDeckPO patch = new PptDeckPO();
        patch.setId(deck.getId());
        patch.setTitle(nextTitle);
        patch.setThemeId(nextThemeId);
        patch.setOutlineJson(outline);
        patch.setRevision(nextRev);
        patch.setUpdatedAt(now);
        pptDeckMapper.updateById(patch);
    }

    public void markRunningStage(PptDeckPO deck, PptStageEnum stage) {
        OffsetDateTime now = OffsetDateTime.now();
        deck.setStatus(PptDeckStatusEnum.RUNNING.getCode());
        deck.setStage(stage.getCode());
        deck.setErrorMsg(null);
        deck.setUpdatedAt(now);
        PptDeckPO patch = new PptDeckPO();
        patch.setStatus(PptDeckStatusEnum.RUNNING.getCode());
        patch.setStage(stage.getCode());
        patch.setUpdatedAt(now);
        updateDeckById(deck.getId(), patch, true);
    }

    public void updateStageCheckpoint(PptDeckPO deck, PptStageEnum stage) {
        OffsetDateTime now = OffsetDateTime.now();
        deck.setStage(stage.getCode());
        deck.setUpdatedAt(now);
        PptDeckPO patch = new PptDeckPO();
        patch.setStage(stage.getCode());
        patch.setUpdatedAt(now);
        updateDeckById(deck.getId(), patch, false);
    }

    public void saveSlidesCheckpoint(PptDeckPO deck, List<PptSlideDTO> slides) {
        OffsetDateTime now = OffsetDateTime.now();
        deck.setSlidesJson(slides);
        deck.setUpdatedAt(now);
        PptDeckPO patch = new PptDeckPO();
        patch.setId(deck.getId());
        patch.setSlidesJson(slides);
        patch.setUpdatedAt(now);
        pptDeckMapper.updateById(patch);
    }

    public void saveDraftSlidesOnly(PptDeckPO deck, List<PptSlideDTO> slides) {
        int nextRev = nextRevision(deck);
        OffsetDateTime now = OffsetDateTime.now();
        deck.setSlidesJson(slides);
        deck.setRevision(nextRev);
        deck.setUpdatedAt(now);
        PptDeckPO patch = new PptDeckPO();
        patch.setId(deck.getId());
        patch.setSlidesJson(slides);
        patch.setRevision(nextRev);
        patch.setUpdatedAt(now);
        pptDeckMapper.updateById(patch);
    }

    public void saveThemeOnly(PptDeckPO deck, String themeId) {
        int nextRev = nextRevision(deck);
        OffsetDateTime now = OffsetDateTime.now();
        deck.setThemeId(themeId);
        deck.setRevision(nextRev);
        deck.setUpdatedAt(now);
        PptDeckPO patch = new PptDeckPO();
        patch.setThemeId(themeId);
        patch.setRevision(nextRev);
        patch.setUpdatedAt(now);
        updateDeckById(deck.getId(), patch, false);
    }

    public void markDeckPaused(PptDeckPO deck, PptStageEnum stage, List<PptSlideDTO> slides) {
        OffsetDateTime pauseTs = OffsetDateTime.now();
        deck.setStatus(PptDeckStatusEnum.PAUSED.getCode());
        deck.setStage(stage.getCode());
        deck.setErrorMsg(null);
        deck.setSlidesJson(slides);
        deck.setUpdatedAt(pauseTs);
        PptDeckPO patch = new PptDeckPO();
        patch.setStatus(PptDeckStatusEnum.PAUSED.getCode());
        patch.setStage(stage.getCode());
        patch.setSlidesJson(slides);
        patch.setUpdatedAt(pauseTs);
        updateDeckById(deck.getId(), patch, true);
    }

    /**
     * 在 PPTX 回读质检通过并上传至对象存储后，一次性提交唯一 {@code artifact} 行与 {@code ppt_deck} 终态。
     */
    public void commitRenderedArtifactAndDeck(
            PptDeckPO deck,
            List<PptSlideDTO> slides,
            String effectiveThemeId,
            String bucket,
            String objectKey,
            byte[] pptxBytes,
            int nextRev) {

        String sha256 = sha256Hex(pptxBytes);
        String themeId = (effectiveThemeId != null && !effectiveThemeId.isBlank())
                ? effectiveThemeId
                : deck.getThemeId();

        Map<String, Object> artifactMeta = new LinkedHashMap<>(8);
        artifactMeta.put("deckId", deck.getId());
        artifactMeta.put("revision", nextRev);
        artifactMeta.put("slideCount", slides.size());
        artifactMeta.put("themeId", themeId);
        artifactMeta.put("stage", "ready");

        artifactManager.update(ArtifactUpdateParam.builder()
                .id(deck.getArtifactId())
                .status(ArtifactStatusEnum.READY.getDbCode())
                .title(deck.getTitle())
                .bucket(bucket)
                .objectKey(objectKey)
                .filename(buildPptxFilename(deck.getTitle()))
                .contentType(PPTX_CONTENT_TYPE)
                .sizeBytes((long) pptxBytes.length)
                .sha256(sha256)
                .meta(artifactMeta)
                .build());

        OffsetDateTime now = OffsetDateTime.now();
        deck.setStatus(PptDeckStatusEnum.READY.getCode());
        deck.setStage(PptStageEnum.RENDER.getCode());
        deck.setErrorMsg(null);
        deck.setThemeId(themeId);
        deck.setSlidesJson(slides);
        deck.setRevision(nextRev);
        deck.setUpdatedAt(now);

        PptDeckPO deckPatch = new PptDeckPO();
        deckPatch.setStatus(PptDeckStatusEnum.READY.getCode());
        deckPatch.setStage(PptStageEnum.RENDER.getCode());
        deckPatch.setThemeId(themeId);
        deckPatch.setSlidesJson(slides);
        deckPatch.setRevision(nextRev);
        deckPatch.setUpdatedAt(now);
        updateDeckById(deck.getId(), deckPatch, true);
    }

    /**
     * 仅落库标记 Deck 与关联 Artifact 为 {@code FAILED}，并返回截断后的安全错误文案供上层推帧。
     */
    public String markDeckFailed(PptDeckPO deck, Throwable ex) {
        String safeMsg = safeErrorMsg(ex);
        OffsetDateTime now = OffsetDateTime.now();
        deck.setStatus(PptDeckStatusEnum.FAILED.getCode());
        deck.setErrorMsg(safeMsg);
        deck.setUpdatedAt(now);
        PptDeckPO patch = new PptDeckPO();
        patch.setStatus(PptDeckStatusEnum.FAILED.getCode());
        patch.setErrorMsg(safeMsg);
        patch.setUpdatedAt(now);
        updateDeckById(deck.getId(), patch, false);
        if (deck.getArtifactId() != null) {
            artifactManager.update(ArtifactUpdateParam.builder()
                    .id(deck.getArtifactId())
                    .status(ArtifactStatusEnum.FAILED.getDbCode())
                    .build());
        }
        return safeMsg;
    }

    private LambdaQueryWrapper<PptDeckPO> buildDeckQueryWrapper(
            Long conversationId, Long artifactId, String status, Integer limit) {
        return Wrappers.<PptDeckPO>lambdaQuery()
                .eq(conversationId != null, PptDeckPO::getConversationId, conversationId)
                .eq(artifactId != null, PptDeckPO::getArtifactId, artifactId)
                .eq(status != null && !status.isBlank(), PptDeckPO::getStatus, status)
                .last(limit != null && limit > 0, "LIMIT " + limit);
    }

    private void updateDeckById(Long deckId, PptDeckPO patch, boolean clearErrorMsg) {
        pptDeckMapper.update(patch, Wrappers.<PptDeckPO>lambdaUpdate()
                .eq(PptDeckPO::getId, deckId)
                .set(clearErrorMsg, PptDeckPO::getErrorMsg, null));
    }

    private static boolean hasGeneratedSlides(List<PptSlideDTO> slides) {
        if (slides == null || slides.isEmpty()) {
            return false;
        }
        for (PptSlideDTO slide : slides) {
            if (slide != null && (PptSlideStatusEnum.READY.matches(slide.getStatus())
                    || PptSlideStatusEnum.FALLBACK.matches(slide.getStatus()))) {
                return true;
            }
        }
        return false;
    }

    public PptDeckVO toDeckVO(PptDeckPO deck) {
        if (deck == null) {
            return null;
        }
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

    public static int nextRevision(PptDeckPO deck) {
        return (deck.getRevision() != null ? deck.getRevision() : 0) + 1;
    }

    public static String buildDownloadUrl(Long artifactId) {
        return artifactId != null ? "/api/artifacts/" + artifactId + "/download" : null;
    }

    public static String buildPptxFilename(String title) {
        String base = (title == null || title.isBlank()) ? "presentation" : title.trim();
        base = base.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (base.length() > 64) {
            base = base.substring(0, 64);
        }
        return base + ".pptx";
    }

    public static String safeErrorMsg(Throwable ex) {
        String msg = ex != null && ex.getMessage() != null ? ex.getMessage() : "Unknown PPT generation error";
        return msg.length() > MAX_ERROR_MSG_LENGTH ? msg.substring(0, MAX_ERROR_MSG_LENGTH) : msg;
    }

    public static boolean hasRenderedOrGeneratedSlides(PptDeckPO deck) {
        return deck != null
                && deck.getSlidesJson() != null
                && !deck.getSlidesJson().isEmpty()
                && !PptDeckStatusEnum.OUTLINE_DRAFT.matches(deck.getStatus());
    }

    public static int countCompletedSlides(List<PptSlideDTO> slides) {
        if (slides == null || slides.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (PptSlideDTO s : slides) {
            if (isSlideCompleted(s)) {
                count++;
            }
        }
        return count;
    }

    public static boolean isSlideCompleted(PptSlideDTO slide) {
        return slide != null
                && (PptSlideStatusEnum.READY.matches(slide.getStatus())
                        || PptSlideStatusEnum.FALLBACK.matches(slide.getStatus()));
    }

    public static int findSlideListIndex(List<PptSlideDTO> slides, int pageIndex) {
        if (slides == null) {
            return -1;
        }
        for (int i = 0; i < slides.size(); i++) {
            if (slides.get(i) != null && slides.get(i).getPageIndex() == pageIndex) {
                return i;
            }
        }
        return -1;
    }

    public static PptOutlineDTO.SlideOutlineItem findOutlineItem(PptOutlineDTO outline, int pageIndex) {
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

    /**
     * 在共享 64 槽分段锁内串行执行 Agent 侧编辑（阻塞等待，与画布编辑共享同一锁数组防并发覆盖）。
     */
    public <T> T executeWithAgentLock(Long deckId, Supplier<T> action) {
        if (deckId == null || deckId <= 0L) {
            throw BusinessException.badRequest("演示文稿 ID 非法");
        }
        ReentrantLock lock = lockForDeck(deckId);
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }

    /**
     * 在共享 64 槽分段锁内执行画布直改（非阻塞 {@code tryLock}，冲突时快速返回 409）。
     */
    public <T> T executeWithCanvasLock(Long deckId, Supplier<T> action) {
        if (deckId == null || deckId <= 0L) {
            throw BusinessException.badRequest("演示文稿 ID 非法");
        }
        ReentrantLock lock = lockForDeck(deckId);
        if (!lock.tryLock()) {
            throw BusinessException.conflict(
                    ErrorCodeEnum.RESOURCE_CONFLICT,
                    "当前演示文稿正在执行其他编辑操作，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }

    /**
     * 按配置默认主题兜底解析视觉主题。
     */
    public PptThemeDTO resolveThemeOrDefault(String themeId) {
        String defaultId = properties != null && properties.getPpt() != null
                ? properties.getPpt().getDefaultThemeId()
                : DEFAULT_THEME_FALLBACK;
        return PptThemeCatalog.getThemeOrDefault(themeId, defaultId);
    }

    private ReentrantLock lockForDeck(Long deckId) {
        int stripe = Math.floorMod(Long.hashCode(deckId), LOCK_STRIPES);
        return deckEditLockStripes[stripe];
    }

    private static ReentrantLock[] createLockStripes() {
        ReentrantLock[] stripes = new ReentrantLock[LOCK_STRIPES];
        for (int i = 0; i < LOCK_STRIPES; i++) {
            stripes[i] = new ReentrantLock();
        }
        return stripes;
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (Exception e) {
            return "";
        }
    }
}
