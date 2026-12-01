package com.mcc.webagent.processor.ppt;

import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.strategy.ppt.image.PptImageStrategy;
import lombok.Getter;
import lombok.Setter;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * PPT 处理器管线共享可变上下文（按职责显式分区 + 5 个场景静态工厂方法，杜绝漏填字段）。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Getter
public class PptPipelineContext {

    // ==================== 1. 场景路由区 ====================
    private final PptPipelineSceneEnum scene;

    // ==================== 2. 输入请求区 ====================
    private final Long userId;
    private final Long conversationId;
    private final Long turnId;
    private final String topic;
    private final Integer slideCount;
    private final List<Long> attachmentIds;
    private final String instruction;
    private final Integer targetPageIndex;
    private final PptSlideDTO incomingSlide;
    private final PptThemeDTO targetTheme;

    // ==================== 3. 领域实体区 ====================
    @Setter
    private PptDeckPO deck;
    @Setter
    private PptThemeDTO theme;

    // ==================== 4. 阶段产物区 ====================
    @Setter
    private List<PptSlideDTO> slides;
    @Setter
    private Map<String, PptImageStrategy.ImageAsset> resolvedImages = Collections.emptyMap();

    // ==================== 5. 运行时回调区 ====================
    private final AgentEventMapper eventMapper;
    private final AtomicBoolean stopRequested;

    private PptPipelineContext(
            PptPipelineSceneEnum scene,
            Long userId,
            Long conversationId,
            Long turnId,
            String topic,
            Integer slideCount,
            List<Long> attachmentIds,
            String instruction,
            Integer targetPageIndex,
            PptSlideDTO incomingSlide,
            PptThemeDTO targetTheme,
            PptDeckPO deck,
            PptThemeDTO theme,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested) {
        this.scene = scene;
        this.userId = userId;
        this.conversationId = conversationId;
        this.turnId = turnId;
        this.topic = topic;
        this.slideCount = slideCount;
        this.attachmentIds = attachmentIds;
        this.instruction = instruction;
        this.targetPageIndex = targetPageIndex;
        this.incomingSlide = incomingSlide;
        this.targetTheme = targetTheme;
        this.deck = deck;
        this.theme = theme;
        this.eventMapper = eventMapper;
        this.stopRequested = stopRequested;
    }

    /**
     * 工厂 1：大纲生成场景（{@code existingDeck} 可为 {@code null}）。
     */
    public static PptPipelineContext forOutlineGenerate(
            Long userId,
            Long conversationId,
            Long turnId,
            PptDeckPO existingDeck,
            String topic,
            Integer slideCount,
            PptThemeDTO theme,
            List<Long> attachmentIds,
            AgentEventMapper eventMapper) {
        return new PptPipelineContext(
                PptPipelineSceneEnum.OUTLINE_GENERATE,
                userId, conversationId, turnId,
                topic, slideCount, attachmentIds,
                null, null, null, null,
                existingDeck, theme,
                eventMapper, null);
    }

    /**
     * 工厂 2：全量幻灯片生成 / 断点续做场景。
     */
    public static PptPipelineContext forDeckGenerate(
            PptDeckPO deck,
            PptThemeDTO theme,
            String instruction,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested) {
        return new PptPipelineContext(
                PptPipelineSceneEnum.DECK_GENERATE,
                deck.getUserId(), deck.getConversationId(), null,
                null, null, null,
                instruction, null, null, null,
                deck, theme,
                eventMapper, stopRequested);
    }

    /**
     * 工厂 3：Agent 单页改稿场景。
     */
    public static PptPipelineContext forAgentSlideRewrite(
            PptDeckPO deck,
            PptThemeDTO theme,
            int targetPageIndex,
            String instruction,
            AgentEventMapper eventMapper) {
        return new PptPipelineContext(
                PptPipelineSceneEnum.REWRITE_SLIDE_BY_AGENT,
                deck.getUserId(), deck.getConversationId(), null,
                null, null, null,
                instruction, targetPageIndex, null, null,
                deck, theme,
                eventMapper, null);
    }

    /**
     * 工厂 4：画布单页结构化微调场景。
     */
    public static PptPipelineContext forCanvasSlideUpdate(
            PptDeckPO deck,
            PptThemeDTO theme,
            int targetPageIndex,
            PptSlideDTO incomingSlide) {
        return new PptPipelineContext(
                PptPipelineSceneEnum.UPDATE_SLIDE_BY_CANVAS,
                deck.getUserId(), deck.getConversationId(), null,
                null, null, null,
                null, targetPageIndex, incomingSlide, null,
                deck, theme,
                null, null);
    }

    /**
     * 工厂 5：视觉主题切换场景（兼容 Agent 与画布双入口，{@code targetTheme} 由 {@link PptThemeSwitchProcessor} 写入 {@code theme}）。
     */
    public static PptPipelineContext forThemeSwitch(
            PptPipelineSceneEnum scene,
            PptDeckPO deck,
            PptThemeDTO currentTheme,
            PptThemeDTO targetTheme,
            AgentEventMapper eventMapper) {
        if (scene != PptPipelineSceneEnum.SWITCH_THEME_BY_AGENT
                && scene != PptPipelineSceneEnum.SWITCH_THEME_BY_CANVAS) {
            throw BusinessException.badRequest("不支持的主题切换场景：" + scene);
        }
        return new PptPipelineContext(
                scene,
                deck.getUserId(), deck.getConversationId(), null,
                null, null, null,
                null, null, null, targetTheme,
                deck, currentTheme,
                eventMapper, null);
    }

    public boolean isStopRequested() {
        return stopRequested != null && stopRequested.get();
    }
}
