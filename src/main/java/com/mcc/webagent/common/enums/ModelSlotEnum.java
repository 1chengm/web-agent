package com.mcc.webagent.common.enums;

import java.util.Optional;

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
     * 通用 Task 工作模式（脚本执行 / Skill SOP / Vue 应用构建）首选模型槽位（缺失回退 CHAT）。
     */
    TASK("task"),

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
    ROUTER("router"),

    /**
     * 对话上下文压缩摘要专用非思考模型槽位（未配置时自动降级 MEMORY -> CHAT）。
     */
    COMPACT("compact");

    private final String code;

    ModelSlotEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public static Optional<ModelSlotEnum> fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim();
        for (ModelSlotEnum slot : values()) {
            if (slot.code.equalsIgnoreCase(normalized)) {
                return Optional.of(slot);
            }
        }
        return Optional.empty();
    }
}
