package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.context.PptRunContext;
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
import com.mcc.webagent.model.param.PptCanvasOutlineUpdateParam;
import com.mcc.webagent.model.param.PptCanvasSlideUpdateParam;
import com.mcc.webagent.model.param.PptCanvasThemeSwitchParam;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.model.vo.PptDeckVO;
import com.mcc.webagent.processor.ppt.PptPipelineContext;
import com.mcc.webagent.processor.ppt.PptPipelineProcessorHelper;
import com.mcc.webagent.service.PptService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/**
 * {@link PptService} 实现：
 * 负责 PPT 主题与文稿查询、画布直改前置入参/归属权/活跃轮次/乐观锁校验、
 * 共享分段锁委托与画布管线触发。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Service
@RequiredArgsConstructor
public class PptServiceImpl implements PptService {

    private final PptDeckManager pptDeckManager;
    private final TurnPersistenceManager turnPersistenceManager;
    private final PptPipelineProcessorHelper pipelineHelper;
    private final WebAgentProperties properties;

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
    public PptDeckVO updateOutlineByCanvas(PptCanvasOutlineUpdateParam param) {
        if (param == null || param.getOutline() == null) {
            throw BusinessException.badRequest("大纲内容不能为空");
        }
        return pptDeckManager.executeWithCanvasLock(param.getDeckId(), () -> {
            PptDeckPO deck = pptDeckManager.findOwnedDeckById(param.getUserId(), param.getDeckId());
            assertMutableForCanvas(deck, param.getRevision());

            PptOutlineDTO outline = param.getOutline();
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

            String nextTitle = (param.getTitle() != null && !param.getTitle().isBlank())
                    ? param.getTitle().trim()
                    : ((outline.getTitle() != null && !outline.getTitle().isBlank())
                            ? outline.getTitle().trim()
                            : deck.getTitle());
            outline.setTitle(nextTitle);

            String nextThemeId = deck.getThemeId();
            if (param.getThemeId() != null && !param.getThemeId().isBlank()) {
                if (!PptThemeCatalog.hasTheme(param.getThemeId())) {
                    throw BusinessException.badRequest("不支持的主题 ID：" + param.getThemeId());
                }
                nextThemeId = param.getThemeId().trim();
            }

            pptDeckManager.updateOutlineOnly(deck, nextTitle, nextThemeId, outline);
            return pptDeckManager.toDeckVO(deck);
        });
    }

    @Override
    public PptDeckVO updateSlideByCanvas(PptCanvasSlideUpdateParam param) {
        if (param == null || param.getSlide() == null) {
            throw BusinessException.badRequest("页面内容不能为空");
        }
        return pptDeckManager.executeWithCanvasLock(param.getDeckId(), () -> {
            PptDeckPO deck = pptDeckManager.findOwnedDeckById(param.getUserId(), param.getDeckId());
            assertMutableForCanvas(deck, param.getRevision());

            List<PptSlideDTO> slides = deck.getSlidesJson();
            if (slides == null || slides.isEmpty()) {
                throw BusinessException.badRequest("当前演示文稿尚未生成幻灯片，无法微调单页");
            }
            int targetPage = param.getPageIndex() != null && param.getPageIndex() > 0
                    ? param.getPageIndex()
                    : param.getSlide().getPageIndex();
            if (PptDeckManager.findSlideListIndex(slides, targetPage) < 0) {
                throw BusinessException.badRequest("指定页码不存在：" + targetPage);
            }

            PptThemeDTO theme = pptDeckManager.resolveThemeOrDefault(deck.getThemeId());
            if (!PptDeckStatusEnum.OUTLINE_DRAFT.matches(deck.getStatus())) {
                pptDeckManager.ensureStableArtifact(deck, null);
            }

            PptPipelineContext ctx = PptPipelineContext.forCanvasSlideUpdate(
                    deck, theme, targetPage, param.getSlide());
            pipelineHelper.execute(ctx);
            return pptDeckManager.toDeckVO(ctx.getDeck());
        });
    }

    @Override
    public PptDeckVO switchThemeByCanvas(PptCanvasThemeSwitchParam param) {
        if (param == null || param.getThemeId() == null || param.getThemeId().isBlank()) {
            throw BusinessException.badRequest("themeId 不能为空");
        }
        if (!PptThemeCatalog.hasTheme(param.getThemeId())) {
            throw BusinessException.badRequest("不支持的主题 ID：" + param.getThemeId());
        }
        return pptDeckManager.executeWithCanvasLock(param.getDeckId(), () -> {
            PptDeckPO deck = pptDeckManager.findOwnedDeckById(param.getUserId(), param.getDeckId());
            assertMutableForCanvas(deck, param.getRevision());

            String normalizedThemeId = param.getThemeId().trim();
            PptThemeDTO currentTheme = pptDeckManager.resolveThemeOrDefault(deck.getThemeId());
            PptThemeDTO targetTheme = pptDeckManager.resolveThemeOrDefault(normalizedThemeId);

            if (PptDeckManager.hasRenderedOrGeneratedSlides(deck)) {
                pptDeckManager.ensureStableArtifact(deck, null);
            }

            PptPipelineContext ctx = PptPipelineContext.forThemeSwitch(
                    deck,
                    currentTheme,
                    targetTheme,
                    PptRunContext.none());
            pipelineHelper.execute(ctx);
            return pptDeckManager.toDeckVO(ctx.getDeck());
        });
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
}
