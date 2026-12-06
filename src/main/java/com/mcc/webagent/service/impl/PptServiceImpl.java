package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.PptThemeCatalog;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.model.request.SwitchPptThemeRequest;
import com.mcc.webagent.model.request.UpdatePptOutlineRequest;
import com.mcc.webagent.model.request.UpdatePptSlideRequest;
import com.mcc.webagent.model.vo.PptDeckVO;
import com.mcc.webagent.processor.ppt.PptPipelineContext;
import com.mcc.webagent.processor.ppt.PptPipelineProcessorHelper;
import com.mcc.webagent.processor.ppt.PptPipelineResult;
import com.mcc.webagent.processor.ppt.PptPipelineSceneEnum;
import com.mcc.webagent.service.PptService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * {@link PptService} 门面实现：
 * 负责前置入参/归属权/乐观锁校验、64 槽分段 {@link ReentrantLock} 并发控制、
 * 场景上下文组装与 {@link PptPipelineProcessorHelper} 处理器链委托，以及纯查询与画布大纲直改。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Service
@RequiredArgsConstructor
public class PptServiceImpl implements PptService {

    private static final int LOCK_STRIPES = 64;

    private final PptDeckManager pptDeckManager;
    private final TurnPersistenceManager turnPersistenceManager;
    private final PptPipelineProcessorHelper pipelineHelper;
    private final WebAgentProperties properties;
    private final ReentrantLock[] deckEditLockStripes = createLockStripes();

    @Override
    public List<PptThemeDTO> listThemes() {
        return PptThemeCatalog.listThemes();
    }

    @Override
    public PptDeckVO getDeckByConversation(Long userId, Long conversationId) {
        if (conversationId == null || conversationId <= 0L) {
            return null;
        }
        PptDeckPO deck = pptDeckManager.findByConversationId(conversationId);
        if (deck == null) {
            return null;
        }
        if (!Objects.equals(userId, deck.getUserId())) {
            throw BusinessException.forbidden("无权访问该演示文稿");
        }
        return pptDeckManager.toDeckVO(deck);
    }

    @Override
    public PptDeckVO getDeckByArtifactId(Long userId, Long artifactId) {
        PptDeckPO deck = pptDeckManager.findOwnedDeckByArtifactId(userId, artifactId);
        return pptDeckManager.toDeckVO(deck);
    }

    @Override
    public String buildAgentDeckSummary(Long userId, Long conversationId) {
        if (conversationId == null || conversationId <= 0L) {
            return "";
        }
        PptDeckPO deck = pptDeckManager.findByConversationId(conversationId);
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

        if (topic == null || topic.isBlank()) {
            throw BusinessException.badRequest("PPT 主题不能为空");
        }
        // 前置归属权校验：杜绝跨用户触发附件摄取或 LLM 调用
        PptDeckPO existing = pptDeckManager.findByConversationId(conversationId);
        if (existing != null && !Objects.equals(userId, existing.getUserId())) {
            throw BusinessException.forbidden("无权修改该会话的演示文稿");
        }

        PptThemeDTO theme = resolveThemeOrDefault(themeId);
        PptPipelineContext ctx = PptPipelineContext.forOutlineGenerate(
                userId, conversationId, turnId, existing, topic, slideCount, theme, attachmentIds, eventMapper);
        PptPipelineResult result = pipelineHelper.execute(ctx);
        return pptDeckManager.toDeckVO(result.getDeck());
    }

    @Override
    public PptDeckVO generateDeck(
            Long userId,
            Long conversationId,
            Long turnId,
            String instruction,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested) {

        PptDeckPO deck = pptDeckManager.findOwnedDeckByConversation(userId, conversationId);
        if (deck.getOutlineJson() == null
                || deck.getOutlineJson().getSlides() == null
                || deck.getOutlineJson().getSlides().isEmpty()) {
            throw BusinessException.badRequest("请先生成 PPT 大纲后再生成完整幻灯片");
        }

        PptThemeDTO theme = resolveThemeOrDefault(deck.getThemeId());
        pptDeckManager.ensureStableArtifact(deck, turnId);

        PptPipelineContext ctx = PptPipelineContext.forDeckGenerate(
                deck, theme, instruction, eventMapper, stopRequested);
        PptPipelineResult result = pipelineHelper.execute(ctx);
        return pptDeckManager.toDeckVO(result.getDeck());
    }

    @Override
    public PptDeckVO rewriteSlideByAgent(
            Long userId,
            Long conversationId,
            int pageIndex,
            String instruction,
            AgentEventMapper eventMapper) {

        PptDeckPO initialDeck = pptDeckManager.findOwnedDeckByConversation(userId, conversationId);
        return executeWithAgentLock(initialDeck.getId(), () -> {
            PptDeckPO deck = pptDeckManager.findOwnedDeckByConversation(userId, conversationId);
            List<PptSlideDTO> slides = deck.getSlidesJson();
            if (slides == null || slides.isEmpty()) {
                throw BusinessException.badRequest("当前演示文稿尚未生成幻灯片页面，请先生成完整 PPT");
            }
            if (PptDeckManager.findSlideListIndex(slides, pageIndex) < 0) {
                throw BusinessException.badRequest("指定页码不存在：" + pageIndex);
            }

            PptThemeDTO theme = resolveThemeOrDefault(deck.getThemeId());
            pptDeckManager.ensureStableArtifact(deck, null);

            PptPipelineContext ctx = PptPipelineContext.forAgentSlideRewrite(
                    deck, theme, pageIndex, instruction, eventMapper);
            PptPipelineResult result = pipelineHelper.execute(ctx);
            return pptDeckManager.toDeckVO(result.getDeck());
        });
    }

    @Override
    public PptDeckVO switchThemeByAgent(
            Long userId,
            Long conversationId,
            String themeId,
            AgentEventMapper eventMapper) {

        if (themeId == null || themeId.isBlank()) {
            throw BusinessException.badRequest("themeId 不能为空");
        }
        if (!PptThemeCatalog.hasTheme(themeId)) {
            throw BusinessException.badRequest("不支持的主题 ID：" + themeId);
        }

        PptDeckPO initialDeck = pptDeckManager.findOwnedDeckByConversation(userId, conversationId);
        return executeWithAgentLock(initialDeck.getId(), () -> {
            PptDeckPO deck = pptDeckManager.findOwnedDeckByConversation(userId, conversationId);
            String normalizedThemeId = themeId.trim();
            PptThemeDTO currentTheme = resolveThemeOrDefault(deck.getThemeId());
            PptThemeDTO targetTheme = resolveThemeOrDefault(normalizedThemeId);

            if (PptDeckManager.hasRenderedOrGeneratedSlides(deck)) {
                pptDeckManager.ensureStableArtifact(deck, null);
            }

            PptPipelineContext ctx = PptPipelineContext.forThemeSwitch(
                    PptPipelineSceneEnum.SWITCH_THEME_BY_AGENT, deck, currentTheme, targetTheme, eventMapper);
            PptPipelineResult result = pipelineHelper.execute(ctx);
            return pptDeckManager.toDeckVO(result.getDeck());
        });
    }

    @Override
    public PptDeckVO updateOutlineByCanvas(Long userId, Long deckId, UpdatePptOutlineRequest request) {
        if (request == null || request.getOutline() == null) {
            throw BusinessException.badRequest("大纲内容不能为空");
        }
        return executeWithCanvasLock(deckId, () -> {
            PptDeckPO deck = pptDeckManager.findOwnedDeckById(userId, deckId);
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
                if (!PptThemeCatalog.hasTheme(request.getThemeId())) {
                    throw BusinessException.badRequest("不支持的主题 ID：" + request.getThemeId());
                }
                nextThemeId = request.getThemeId().trim();
            }

            pptDeckManager.updateOutlineOnly(deck, nextTitle, nextThemeId, outline);
            return pptDeckManager.toDeckVO(deck);
        });
    }

    @Override
    public PptDeckVO updateSlideByCanvas(Long userId, Long deckId, UpdatePptSlideRequest request) {
        if (request == null || request.getSlide() == null) {
            throw BusinessException.badRequest("页面内容不能为空");
        }
        return executeWithCanvasLock(deckId, () -> {
            PptDeckPO deck = pptDeckManager.findOwnedDeckById(userId, deckId);
            assertMutableForCanvas(deck, request.getRevision());

            List<PptSlideDTO> slides = deck.getSlidesJson();
            if (slides == null || slides.isEmpty()) {
                throw BusinessException.badRequest("当前演示文稿尚未生成幻灯片，无法微调单页");
            }
            int targetPage = request.getPageIndex() != null && request.getPageIndex() > 0
                    ? request.getPageIndex()
                    : request.getSlide().getPageIndex();
            if (PptDeckManager.findSlideListIndex(slides, targetPage) < 0) {
                throw BusinessException.badRequest("指定页码不存在：" + targetPage);
            }

            PptThemeDTO theme = resolveThemeOrDefault(deck.getThemeId());
            if (!PptDeckStatusEnum.OUTLINE_DRAFT.matches(deck.getStatus())) {
                pptDeckManager.ensureStableArtifact(deck, null);
            }

            PptPipelineContext ctx = PptPipelineContext.forCanvasSlideUpdate(
                    deck, theme, targetPage, request.getSlide());
            PptPipelineResult result = pipelineHelper.execute(ctx);
            return pptDeckManager.toDeckVO(result.getDeck());
        });
    }

    @Override
    public PptDeckVO switchThemeByCanvas(Long userId, Long deckId, SwitchPptThemeRequest request) {
        if (request == null || request.getThemeId() == null || request.getThemeId().isBlank()) {
            throw BusinessException.badRequest("themeId 不能为空");
        }
        if (!PptThemeCatalog.hasTheme(request.getThemeId())) {
            throw BusinessException.badRequest("不支持的主题 ID：" + request.getThemeId());
        }
        return executeWithCanvasLock(deckId, () -> {
            PptDeckPO deck = pptDeckManager.findOwnedDeckById(userId, deckId);
            assertMutableForCanvas(deck, request.getRevision());

            String normalizedThemeId = request.getThemeId().trim();
            PptThemeDTO currentTheme = resolveThemeOrDefault(deck.getThemeId());
            PptThemeDTO targetTheme = resolveThemeOrDefault(normalizedThemeId);

            if (PptDeckManager.hasRenderedOrGeneratedSlides(deck)) {
                pptDeckManager.ensureStableArtifact(deck, null);
            }

            PptPipelineContext ctx = PptPipelineContext.forThemeSwitch(
                    PptPipelineSceneEnum.SWITCH_THEME_BY_CANVAS, deck, currentTheme, targetTheme, null);
            PptPipelineResult result = pipelineHelper.execute(ctx);
            return pptDeckManager.toDeckVO(result.getDeck());
        });
    }

    private PptDeckVO executeWithAgentLock(Long deckId, Supplier<PptDeckVO> action) {
        ReentrantLock lock = lockForDeck(deckId);
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }

    private PptDeckVO executeWithCanvasLock(Long deckId, Supplier<PptDeckVO> action) {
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

    private PptThemeDTO resolveThemeOrDefault(String themeId) {
        String defaultId = properties != null && properties.getPpt() != null
                ? properties.getPpt().getDefaultThemeId()
                : "editorial";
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
}
