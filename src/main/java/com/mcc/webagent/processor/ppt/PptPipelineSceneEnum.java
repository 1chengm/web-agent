package com.mcc.webagent.processor.ppt;

/**
 * PPT 处理器管线场景枚举（作为 {@code ProcessorTypeAware#type()} 的取值来源）。
 * <p>内聚声明每个场景的异常兜底策略（{@link #failDeckOnError}）与中间检查点落库策略
 * （{@link #checkpointIntermediateStages}），从结构上杜绝编辑/换主题失败污染已就绪的 Deck。</p>
 *
 * @author web-agent
 * @since 2026-12-02
 */
public enum PptPipelineSceneEnum {

    /**
     * 生成/重生成结构化大纲（含可选附件文档摄取）。
     */
    OUTLINE_GENERATE("OUTLINE_GENERATE", false, false),

    /**
     * 全量生成/断点续做完整幻灯片（SLIDES → IMAGES → RENDER）。
     */
    DECK_GENERATE("DECK_GENERATE", true, true),

    /**
     * 对话式单页 AI 重写（REWRITE → IMAGES → RENDER）。
     */
    REWRITE_SLIDE_BY_AGENT("REWRITE_SLIDE_BY_AGENT", false, false),

    /**
     * 画布手工微调单页（UPDATE → [OUTLINE_DRAFT 短路 | IMAGES → RENDER]）。
     */
    UPDATE_SLIDE_BY_CANVAS("UPDATE_SLIDE_BY_CANVAS", false, false),

    /**
     * 对话式切换视觉主题（SWITCH_THEME → [无页面短路 | IMAGES → RENDER]）。
     */
    SWITCH_THEME_BY_AGENT("SWITCH_THEME_BY_AGENT", false, false),

    /**
     * 画布切换视觉主题（SWITCH_THEME → [无页面短路 | IMAGES → RENDER]）。
     */
    SWITCH_THEME_BY_CANVAS("SWITCH_THEME_BY_CANVAS", false, false);

    private final String code;
    private final boolean failDeckOnError;
    private final boolean checkpointIntermediateStages;

    PptPipelineSceneEnum(String code, boolean failDeckOnError, boolean checkpointIntermediateStages) {
        this.code = code;
        this.failDeckOnError = failDeckOnError;
        this.checkpointIntermediateStages = checkpointIntermediateStages;
    }

    public String getCode() {
        return code;
    }

    /**
     * 该场景发生未捕获阶段异常时，是否将 Deck 与 Artifact 标记为 {@code FAILED}。
     */
    public boolean isFailDeckOnError() {
        return failDeckOnError;
    }

    /**
     * 该场景是否允许在 {@code IMAGES} / {@code RENDER} 中途落库中间阶段检查点。
     * <p>为 {@code false} 时（全部编辑/换主题场景），确保中途异常对数据库零污染。</p>
     */
    public boolean isCheckpointIntermediateStages() {
        return checkpointIntermediateStages;
    }
}
