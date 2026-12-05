package com.mcc.webagent.common.enums;

/**
 * {@code webagent.models.slots} 中内置的 MVP 模型槽位枚举。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum ModelSlotEnum {

    /**
     * 主对话与需求理解模型槽位。
     */
    CHAT("chat"),

    /**
     * Vue 应用代码生成与编译修复模型槽位。
     */
    BUILDER("builder"),

    /**
     * 长期记忆提取与会话派生摘要轻量模型槽位。
     */
    MEMORY("memory"),

    /**
     * PPT 大纲规划与逐页内容生成模型槽位。
     */
    PPT("ppt"),

    /**
     * IM 渠道 Slow Path 轻量意图分类路由模型槽位（非思考、低延迟、JSON 输出）。
     */
    ROUTER("router");

    private final String code;

    ModelSlotEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
