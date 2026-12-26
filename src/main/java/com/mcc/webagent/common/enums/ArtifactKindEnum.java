package com.mcc.webagent.common.enums;

/**
 * 产物类型枚举，覆盖数据库字段 {@code artifact.kind} 与前端画布 SSE 协议。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum ArtifactKindEnum {

    /**
     * 画布协议类型：交互式 Vue Web 应用。
     */
    WEB_APP("web_app"),

    /**
     * MinIO 归档包：静态站点构建产物 {@code dist.tar.gz}。
     */
    SITE_DIST("site_dist"),

    /**
     * MinIO 归档包：站点源代码归档 {@code src.tar.gz}。
     */
    SITE_SRC("site_src"),

    /**
     * 画布协议类型：交互式 PPT 演示文稿（与 {@code WEB_APP} 严格对称）。
     */
    PPT("ppt"),

    /**
     * MinIO 归档包：原生可编辑 {@code .pptx} 文件（与 {@code SITE_DIST} 严格对称）。
     */
    PPT_FILE("ppt_file"),

    /**
     * M4 预留类型：PPT 幻灯片预览。
     */
    PPT_PREVIEW("ppt_preview"),

    /**
     * M4 预留类型：深度研究报告产物。
     */
    RESEARCH_REPORT("research_report"),

    /**
     * M4 预留类型：用户上传附件。
     */
    UPLOAD("upload"),

    /**
     * 通用 Task 沙箱脚本产出的工作区交付文件（图表 / CSV / Excel / PDF / 代码 / 报告等）。
     */
    WORKSPACE_FILE("workspace_file"),

    /**
     * 大体积工具输出转存产物。
     */
    TOOL_OFFLOAD("tool_offload"),

    /**
     * Chat 模式 Web 端内联轻量级交互式 HTML/SVG 卡片组件。
     */
    INLINE_WIDGET("inline_widget");

    private final String code;

    ArtifactKindEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
