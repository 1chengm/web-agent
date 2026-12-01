package com.mcc.webagent.agent.event;

import com.mcc.webagent.common.enums.ArtifactKindEnum;
import com.mcc.webagent.common.enums.ArtifactStatusEnum;
import com.mcc.webagent.common.enums.EventSourceEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.po.PptDeckPO;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * PPT 阶段 SSE 帧统一发送纯静态工具类（无状态、不注册 Bean）。
 * <p>集中收口 {@code outline} / {@code slide_ready} / {@code paused} / {@code ready} /
 * {@code failed} / {@code status} 帧格式，所有方法在 {@code eventMapper == null} 时静默空操作。</p>
 *
 * @author web-agent
 * @since 2026-12-02
 */
public final class PptEventEmitter {

    private PptEventEmitter() {
    }

    public static void emitOutlineFrame(AgentEventMapper eventMapper, PptDeckPO deck) {
        if (eventMapper == null || deck == null) {
            return;
        }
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

    public static void emitSlideReadyFrame(
            AgentEventMapper eventMapper,
            PptDeckPO deck,
            String effectiveThemeId,
            PptSlideDTO slide,
            int readyPages,
            int totalPages) {
        if (eventMapper == null || deck == null || slide == null) {
            return;
        }
        String themeId = (effectiveThemeId != null && !effectiveThemeId.isBlank())
                ? effectiveThemeId
                : deck.getThemeId();
        Map<String, Object> meta = new LinkedHashMap<>(8);
        meta.put("stage", "slide_ready");
        meta.put("deckId", deck.getId());
        meta.put("status", PptDeckStatusEnum.RUNNING.getCode());
        meta.put("themeId", themeId);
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

    public static void emitPausedFrame(
            AgentEventMapper eventMapper, PptDeckPO deck, int readyPages, int totalPages) {
        if (eventMapper == null || deck == null) {
            return;
        }
        Map<String, Object> meta = new LinkedHashMap<>(8);
        meta.put("stage", "paused");
        meta.put("deckId", deck.getId());
        meta.put("status", PptDeckStatusEnum.PAUSED.getCode());
        meta.put("themeId", deck.getThemeId());
        meta.put("readyPages", readyPages);
        meta.put("totalPages", totalPages);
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

    public static void emitReadyFrame(AgentEventMapper eventMapper, PptDeckPO deck, int slideCount) {
        if (eventMapper == null || deck == null) {
            return;
        }
        Map<String, Object> meta = new LinkedHashMap<>(8);
        meta.put("stage", "ready");
        meta.put("deckId", deck.getId());
        meta.put("status", PptDeckStatusEnum.READY.getCode());
        meta.put("themeId", deck.getThemeId());
        meta.put("revision", deck.getRevision());
        meta.put("slideCount", slideCount);
        eventMapper.emitArtifactUpdate(
                deck.getArtifactId(),
                ArtifactKindEnum.PPT,
                ArtifactStatusEnum.READY,
                deck.getTitle(),
                null,
                deck.getRevision(),
                null,
                PptDeckManager.buildDownloadUrl(deck.getArtifactId()),
                meta);
    }

    public static void emitFailedFrame(AgentEventMapper eventMapper, PptDeckPO deck, String safeErrorMsg) {
        if (eventMapper == null || deck == null) {
            return;
        }
        Map<String, Object> meta = new LinkedHashMap<>(8);
        meta.put("stage", "failed");
        meta.put("deckId", deck.getId());
        meta.put("status", PptDeckStatusEnum.FAILED.getCode());
        meta.put("errorMsg", safeErrorMsg);
        eventMapper.emitArtifactUpdate(
                deck.getArtifactId(),
                ArtifactKindEnum.PPT,
                ArtifactStatusEnum.FAILED,
                deck.getTitle(),
                null,
                deck.getRevision(),
                null,
                null,
                meta);
    }

    public static void emitStatus(AgentEventMapper eventMapper, String message) {
        if (eventMapper == null || message == null || message.isBlank()) {
            return;
        }
        eventMapper.emitStatus(EventSourceEnum.PPT_MAKER, message);
    }
}
