package com.mcc.webagent.processor.ppt;

/**
 * PPT 处理器降序排序权重集中常量表（数值越大越先执行，禁止在处理器中硬编码裸数字）。
 *
 * @author web-agent
 * @since 2026-12-02
 */
public final class PptProcessorOrder {

    private PptProcessorOrder() {
    }

    /** Stage 1：大纲生成（含附件摄取）。 */
    public static final int OUTLINE_GENERATE = 800;

    /** Stage 2：全量并发填页（仅 DECK_GENERATE）。 */
    public static final int SLIDES_GENERATE = 700;

    /** Stage 2：Agent 单页重写（仅 REWRITE_SLIDE_BY_AGENT）。 */
    public static final int AGENT_SLIDE_REWRITE = 700;

    /** Stage 2：画布单页结构化微调（仅 UPDATE_SLIDE_BY_CANVAS）。 */
    public static final int CANVAS_SLIDE_UPDATE = 700;

    /** Stage 2：视觉主题切换（仅 SWITCH_THEME_*）。 */
    public static final int THEME_SWITCH = 700;

    /** Stage 3：主题配图并发解析与 MinIO 缓存复用（后 5 场景共享）。 */
    public static final int IMAGE_RESOLVE = 500;

    /** Stage 4：原生 POI 渲染、回读质检、上传与原子提交（后 5 场景共享）。 */
    public static final int RENDER_EXPORT = 100;
}
