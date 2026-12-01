package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import com.mcc.webagent.common.enums.PptStageEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.mapper.ArtifactMapper;
import com.mcc.webagent.mapper.PptDeckMapper;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptSourceSectionDTO;
import com.mcc.webagent.model.po.ArtifactPO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.model.vo.PptDeckVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * PPT 演示文稿与稳定产物（{@code ppt_deck} / {@code artifact}）持久化管理器。
 * <p>严格遵守单向分层边界：零 {@code agent.*} 包依赖，仅负责数据库读写、归属校验、
 * 状态检查点落库与 VO 转换，SSE 推帧由上层调用 {@code PptEventEmitter} 完成。</p>
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
@RequiredArgsConstructor
public class PptDeckManager {

    public static final String PPTX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.presentationml.presentation";
    private static final String JSONB_TYPE_HANDLER_MAPPING =
            "typeHandler=com.mcc.webagent.config.PgJsonbTypeHandler";
    private static final int MAX_ERROR_MSG_LENGTH = 500;

    private final PptDeckMapper pptDeckMapper;

    private final ArtifactMapper artifactMapper;

    public PptDeckPO findByConversationId(Long conversationId) {
        if (conversationId == null || conversationId <= 0L) {
            return null;
        }
        return pptDeckMapper.selectOne(new LambdaQueryWrapper<PptDeckPO>()
                .eq(PptDeckPO::getConversationId, conversationId)
                .last("LIMIT 1"));
    }

    public PptDeckPO findByArtifactId(Long artifactId) {
        if (artifactId == null || artifactId <= 0L) {
            return null;
        }
        return pptDeckMapper.selectOne(new LambdaQueryWrapper<PptDeckPO>()
                .eq(PptDeckPO::getArtifactId, artifactId)
                .last("LIMIT 1"));
    }

    public PptDeckPO requireOwnedDeckByConversation(Long userId, Long conversationId) {
        PptDeckPO deck = findByConversationId(conversationId);
        if (deck == null) {
            throw BusinessException.notFound("当前会话尚未创建 PPT 演示文稿");
        }
        if (!Objects.equals(userId, deck.getUserId())) {
            throw BusinessException.forbidden("无权操作该演示文稿");
        }
        return deck;
    }

    public PptDeckPO requireOwnedDeckById(Long userId, Long deckId) {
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

    public PptDeckPO requireOwnedDeckByArtifactId(Long userId, Long artifactId) {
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

    public void ensureStableArtifact(PptDeckPO deck, Long turnId) {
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

    public ArtifactPO createInitialPptArtifact(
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
            return existing;
        }

        ArtifactPO artifact = createInitialPptArtifact(userId, conversationId, turnId, outline.getTitle(), now);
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
        artifactMapper.update(null, new LambdaUpdateWrapper<ArtifactPO>()
                .eq(ArtifactPO::getId, deck.getArtifactId())
                .set(ArtifactPO::getTitle, deck.getTitle())
                .set(ArtifactPO::getMeta, meta, JSONB_TYPE_HANDLER_MAPPING));
    }

    public void updateOutlineOnly(PptDeckPO deck, String nextTitle, String nextThemeId, PptOutlineDTO outline) {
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
    }

    public void markRunningStage(PptDeckPO deck, PptStageEnum stage) {
        OffsetDateTime now = OffsetDateTime.now();
        deck.setStatus(PptDeckStatusEnum.RUNNING.getCode());
        deck.setStage(stage.getCode());
        deck.setErrorMsg(null);
        deck.setUpdatedAt(now);
        pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                .eq(PptDeckPO::getId, deck.getId())
                .set(PptDeckPO::getStatus, PptDeckStatusEnum.RUNNING.getCode())
                .set(PptDeckPO::getStage, stage.getCode())
                .set(PptDeckPO::getErrorMsg, null)
                .set(PptDeckPO::getUpdatedAt, now));
    }

    public void updateStageCheckpoint(PptDeckPO deck, PptStageEnum stage) {
        OffsetDateTime now = OffsetDateTime.now();
        deck.setStage(stage.getCode());
        deck.setUpdatedAt(now);
        pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                .eq(PptDeckPO::getId, deck.getId())
                .set(PptDeckPO::getStage, stage.getCode())
                .set(PptDeckPO::getUpdatedAt, now));
    }

    public void saveSlidesCheckpoint(PptDeckPO deck, List<PptSlideDTO> slides) {
        OffsetDateTime now = OffsetDateTime.now();
        deck.setSlidesJson(slides);
        deck.setUpdatedAt(now);
        pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                .eq(PptDeckPO::getId, deck.getId())
                .set(PptDeckPO::getSlidesJson, slides, JSONB_TYPE_HANDLER_MAPPING)
                .set(PptDeckPO::getUpdatedAt, now));
    }

    public void saveDraftSlidesOnly(PptDeckPO deck, List<PptSlideDTO> slides) {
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

    public void saveThemeOnly(PptDeckPO deck, String themeId) {
        int nextRev = nextRevision(deck);
        OffsetDateTime now = OffsetDateTime.now();
        deck.setThemeId(themeId);
        deck.setRevision(nextRev);
        deck.setUpdatedAt(now);
        pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                .eq(PptDeckPO::getId, deck.getId())
                .set(PptDeckPO::getThemeId, themeId)
                .set(PptDeckPO::getRevision, nextRev)
                .set(PptDeckPO::getUpdatedAt, now));
    }

    public void markDeckPaused(PptDeckPO deck, PptStageEnum stage, List<PptSlideDTO> slides) {
        OffsetDateTime pauseTs = OffsetDateTime.now();
        deck.setStatus(PptDeckStatusEnum.PAUSED.getCode());
        deck.setStage(stage.getCode());
        deck.setErrorMsg(null);
        deck.setSlidesJson(slides);
        deck.setUpdatedAt(pauseTs);
        pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                .eq(PptDeckPO::getId, deck.getId())
                .set(PptDeckPO::getStatus, PptDeckStatusEnum.PAUSED.getCode())
                .set(PptDeckPO::getStage, stage.getCode())
                .set(PptDeckPO::getErrorMsg, null)
                .set(PptDeckPO::getSlidesJson, slides, JSONB_TYPE_HANDLER_MAPPING)
                .set(PptDeckPO::getUpdatedAt, pauseTs));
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

        artifactMapper.update(null, new LambdaUpdateWrapper<ArtifactPO>()
                .eq(ArtifactPO::getId, deck.getArtifactId())
                .set(ArtifactPO::getStatus, ArtifactStatusEnum.READY.getDbCode())
                .set(ArtifactPO::getTitle, deck.getTitle())
                .set(ArtifactPO::getBucket, bucket)
                .set(ArtifactPO::getObjectKey, objectKey)
                .set(ArtifactPO::getFilename, buildPptxFilename(deck.getTitle()))
                .set(ArtifactPO::getContentType, PPTX_CONTENT_TYPE)
                .set(ArtifactPO::getSizeBytes, (long) pptxBytes.length)
                .set(ArtifactPO::getSha256, sha256)
                .set(ArtifactPO::getMeta, artifactMeta, JSONB_TYPE_HANDLER_MAPPING));

        OffsetDateTime now = OffsetDateTime.now();
        deck.setStatus(PptDeckStatusEnum.READY.getCode());
        deck.setStage(PptStageEnum.RENDER.getCode());
        deck.setErrorMsg(null);
        deck.setThemeId(themeId);
        deck.setSlidesJson(slides);
        deck.setRevision(nextRev);
        deck.setUpdatedAt(now);

        pptDeckMapper.update(null, new LambdaUpdateWrapper<PptDeckPO>()
                .eq(PptDeckPO::getId, deck.getId())
                .set(PptDeckPO::getStatus, PptDeckStatusEnum.READY.getCode())
                .set(PptDeckPO::getStage, PptStageEnum.RENDER.getCode())
                .set(PptDeckPO::getErrorMsg, null)
                .set(PptDeckPO::getThemeId, themeId)
                .set(PptDeckPO::getSlidesJson, slides, JSONB_TYPE_HANDLER_MAPPING)
                .set(PptDeckPO::getRevision, nextRev)
                .set(PptDeckPO::getUpdatedAt, now));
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
        return safeMsg;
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

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (Exception e) {
            return "";
        }
    }
}
