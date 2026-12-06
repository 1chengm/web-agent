package com.mcc.webagent.service;

import com.mcc.webagent.agent.context.PptRunContext;
import com.mcc.webagent.model.param.PptAgentThemeSwitchParam;
import com.mcc.webagent.model.param.PptDeckGenerateParam;
import com.mcc.webagent.model.param.PptOutlineGenerateParam;
import com.mcc.webagent.model.param.PptSlideRewriteParam;
import com.mcc.webagent.model.vo.PptDeckVO;

/**
 * PPT Agent 编排与多阶段生成工作流服务接口（纯业务 {@code *Param} 与运行态 {@link PptRunContext} 双参分离）。
 *
 * @author web-agent
 * @since 2026-12-06
 */
public interface PptWorkflowService {

    /**
     * 构建供 {@code PptModeHandler} 每轮执行前注入的轻量 Deck 状态摘要，防止画布直改后对话失步。
     */
    String buildAgentDeckSummary(Long userId, Long conversationId);

    /**
     * 阶段 1（OUTLINE）：摄取参考文档（可选）并生成结构化大纲草稿，支持同会话 Upsert 幂等重答。
     */
    PptDeckVO generateOutline(PptOutlineGenerateParam param, PptRunContext runContext);

    /**
     * 阶段 2–4（SLIDES -> IMAGES -> RENDER）：按大纲并发填页、支持 PAUSED 断点续做与单页 FALLBACK 降级，
     * 渲染原生 {@code .pptx} 并原地更新唯一 {@code artifact} 行。
     */
    PptDeckVO generateDeck(PptDeckGenerateParam param, PptRunContext runContext);

    /**
     * 对话式单页改稿（由 {@code edit_ppt_slide} 工具调用）：重生成指定页并同步重渲染归档。
     */
    PptDeckVO rewriteSlideByAgent(PptSlideRewriteParam param, PptRunContext runContext);

    /**
     * 对话式换主题（由 {@code switch_ppt_theme} 工具调用）：已有页面时同步重渲染归档。
     */
    PptDeckVO switchThemeByAgent(PptAgentThemeSwitchParam param, PptRunContext runContext);
}
