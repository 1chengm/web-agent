package com.mcc.webagent.service;

import com.mcc.webagent.agent.event.AgentEventMapper;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.model.request.SwitchPptThemeRequest;
import com.mcc.webagent.model.request.UpdatePptOutlineRequest;
import com.mcc.webagent.model.request.UpdatePptSlideRequest;
import com.mcc.webagent.model.vo.PptDeckVO;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * PPT 演示文稿核心业务服务接口（严禁暴露任何 {@code model.po.*} 类型）。
 *
 * @author web-agent
 * @since 2026-11-28
 */
public interface PptService {

    /**
     * 获取全部可用视觉主题列表（后端唯一数据源）。
     */
    List<PptThemeDTO> listThemes();

    /**
     * 按会话 ID 查询归属当前用户的最新 PPT 演示文稿，不存在时返回 {@code null}。
     */
    PptDeckVO getDeckByConversation(Long userId, Long conversationId);

    /**
     * 按产物 ID 查询归属当前用户的 PPT 演示文稿（供 {@code GET /api/artifacts/{id}/content} 调用）。
     */
    PptDeckVO getDeckByArtifactId(Long userId, Long artifactId);

    /**
     * 构建供 {@code PptModeHandler} 每轮执行前注入的轻量 Deck 状态摘要，防止画布直改后对话失步。
     */
    String buildAgentDeckSummary(Long userId, Long conversationId);

    /**
     * 阶段 1（OUTLINE）：摄取参考文档（可选）并生成结构化大纲草稿，支持同会话 Upsert 幂等重答。
     */
    PptDeckVO generateOutline(
            Long userId,
            Long conversationId,
            Long turnId,
            String topic,
            Integer slideCount,
            String themeId,
            List<Long> attachmentIds,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested);

    /**
     * 阶段 2–4（SLIDES -> IMAGES -> RENDER）：按大纲并发填页、支持 PAUSED 断点续做与单页 FALLBACK 降级，
     * 渲染原生 {@code .pptx} 并原地更新唯一 {@code artifact} 行。
     */
    PptDeckVO generateDeck(
            Long userId,
            Long conversationId,
            Long turnId,
            String instruction,
            AgentEventMapper eventMapper,
            AtomicBoolean stopRequested);

    /**
     * 对话式单页改稿（由 {@code edit_ppt_slide} 工具调用）：重生成指定页并同步重渲染归档。
     */
    PptDeckVO rewriteSlideByAgent(
            Long userId,
            Long conversationId,
            int pageIndex,
            String instruction,
            AgentEventMapper eventMapper);

    /**
     * 对话式换主题（由 {@code switch_ppt_theme} 工具调用）：已有页面时同步重渲染归档。
     */
    PptDeckVO switchThemeByAgent(
            Long userId,
            Long conversationId,
            String themeId,
            AgentEventMapper eventMapper);

    /**
     * 画布手工编辑大纲：仅落库并递增 revision，不触发 POI 渲染。
     */
    PptDeckVO updateOutlineByCanvas(Long userId, Long deckId, UpdatePptOutlineRequest request);

    /**
     * 画布单页结构化微调：已有 slides 时同步重渲染 {@code .pptx} 并原地更新唯一 {@code artifact} 行。
     */
    PptDeckVO updateSlideByCanvas(Long userId, Long deckId, UpdatePptSlideRequest request);

    /**
     * 画布切换主题：已有 slides 时同步重渲染 {@code .pptx} 并原地更新唯一 {@code artifact} 行；大纲态仅改库。
     */
    PptDeckVO switchThemeByCanvas(Long userId, Long deckId, SwitchPptThemeRequest request);
}
