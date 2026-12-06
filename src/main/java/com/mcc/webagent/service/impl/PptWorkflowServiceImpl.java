package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.context.PptRunContext;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.PptThemeCatalog;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.model.param.PptAgentThemeSwitchParam;
import com.mcc.webagent.model.param.PptDeckGenerateParam;
import com.mcc.webagent.model.param.PptOutlineGenerateParam;
import com.mcc.webagent.model.param.PptSlideRewriteParam;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.model.vo.PptDeckVO;
import com.mcc.webagent.processor.ppt.PptPipelineContext;
import com.mcc.webagent.processor.ppt.PptPipelineProcessorHelper;
import com.mcc.webagent.service.PptWorkflowService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/**
 * {@link PptWorkflowService} 实现：
 * 负责 Agent 侧 Deck 摘要构建、多阶段大纲/幻灯片/配图/导出流水线编排，
 * 以及与画布共享 64 槽分段锁的对话式单页改稿与主题切换。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Service
@RequiredArgsConstructor
public class PptWorkflowServiceImpl implements PptWorkflowService {

    private final PptDeckManager pptDeckManager;
    private final PptPipelineProcessorHelper pipelineHelper;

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
    public PptDeckVO generateOutline(PptOutlineGenerateParam param, PptRunContext runContext) {
        if (param == null || param.getTopic() == null || param.getTopic().isBlank()) {
            throw BusinessException.badRequest("PPT 主题不能为空");
        }
        // 前置归属权校验：杜绝跨用户触发附件摄取或 LLM 调用
        PptDeckPO existing = pptDeckManager.findByConversationId(param.getConversationId());
        if (existing != null && !Objects.equals(param.getUserId(), existing.getUserId())) {
            throw BusinessException.forbidden("无权修改该会话的演示文稿");
        }

        PptThemeDTO theme = pptDeckManager.resolveThemeOrDefault(param.getThemeId());
        PptPipelineContext ctx = PptPipelineContext.forOutlineGenerate(
                param, existing, theme, PptRunContext.orNone(runContext));
        pipelineHelper.execute(ctx);
        return pptDeckManager.toDeckVO(ctx.getDeck());
    }

    @Override
    public PptDeckVO generateDeck(PptDeckGenerateParam param, PptRunContext runContext) {
        if (param == null) {
            throw BusinessException.badRequest("PPT 生成参数不能为空");
        }
        PptDeckPO deck = pptDeckManager.findOwnedDeckByConversation(param.getUserId(), param.getConversationId());
        if (deck.getOutlineJson() == null
                || deck.getOutlineJson().getSlides() == null
                || deck.getOutlineJson().getSlides().isEmpty()) {
            throw BusinessException.badRequest("请先生成 PPT 大纲后再生成完整幻灯片");
        }

        PptThemeDTO theme = pptDeckManager.resolveThemeOrDefault(deck.getThemeId());
        pptDeckManager.ensureStableArtifact(deck, param.getTurnId());

        PptPipelineContext ctx = PptPipelineContext.forDeckGenerate(
                deck, theme, param.getInstruction(), PptRunContext.orNone(runContext));
        pipelineHelper.execute(ctx);
        return pptDeckManager.toDeckVO(ctx.getDeck());
    }

    @Override
    public PptDeckVO rewriteSlideByAgent(PptSlideRewriteParam param, PptRunContext runContext) {
        if (param == null || param.getPageIndex() == null || param.getPageIndex() < 1) {
            throw BusinessException.badRequest("指定页码必须大于等于 1");
        }
        PptDeckPO initialDeck = pptDeckManager.findOwnedDeckByConversation(
                param.getUserId(), param.getConversationId());
        return pptDeckManager.executeWithAgentLock(initialDeck.getId(), () -> {
            PptDeckPO deck = pptDeckManager.findOwnedDeckByConversation(
                    param.getUserId(), param.getConversationId());
            List<PptSlideDTO> slides = deck.getSlidesJson();
            if (slides == null || slides.isEmpty()) {
                throw BusinessException.badRequest("当前演示文稿尚未生成幻灯片页面，请先生成完整 PPT");
            }
            int pageIndex = param.getPageIndex();
            if (PptDeckManager.findSlideListIndex(slides, pageIndex) < 0) {
                throw BusinessException.badRequest("指定页码不存在：" + pageIndex);
            }

            PptThemeDTO theme = pptDeckManager.resolveThemeOrDefault(deck.getThemeId());
            pptDeckManager.ensureStableArtifact(deck, null);

            PptPipelineContext ctx = PptPipelineContext.forAgentSlideRewrite(
                    deck, theme, pageIndex, param.getInstruction(), PptRunContext.orNone(runContext));
            pipelineHelper.execute(ctx);
            return pptDeckManager.toDeckVO(ctx.getDeck());
        });
    }

    @Override
    public PptDeckVO switchThemeByAgent(PptAgentThemeSwitchParam param, PptRunContext runContext) {
        if (param == null || param.getThemeId() == null || param.getThemeId().isBlank()) {
            throw BusinessException.badRequest("themeId 不能为空");
        }
        if (!PptThemeCatalog.hasTheme(param.getThemeId())) {
            throw BusinessException.badRequest("不支持的主题 ID：" + param.getThemeId());
        }

        PptDeckPO initialDeck = pptDeckManager.findOwnedDeckByConversation(
                param.getUserId(), param.getConversationId());
        return pptDeckManager.executeWithAgentLock(initialDeck.getId(), () -> {
            PptDeckPO deck = pptDeckManager.findOwnedDeckByConversation(
                    param.getUserId(), param.getConversationId());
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
                    PptRunContext.orNone(runContext));
            pipelineHelper.execute(ctx);
            return pptDeckManager.toDeckVO(ctx.getDeck());
        });
    }
}
