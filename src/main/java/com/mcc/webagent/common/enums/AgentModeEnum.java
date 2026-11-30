package com.mcc.webagent.common.enums;

import java.util.Locale;
import java.util.Optional;

/**
 * 支持的会话交互模式枚举，映射至 AgentScope 的 {@code agent_id}。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum AgentModeEnum {

    /**
     * 纯对话模式（不启用沙箱与构建工具）。
     */
    CHAT("chat", "chat", true),

    /**
     * Vue Web 应用构建工作台模式（启用隔离 Runtime B 沙箱构建器）。
     */
    WEB_APP("web_app", "web-app", true),

    /**
     * PPT 演示文稿生成模式（无沙箱、原生 POI 渲染与前后端同源画布预览）。
     */
    PPT("ppt", "ppt-maker", true),

    /**
     * M4 预留模式：深度研究报告生成。
     */
    DEEP_RESEARCH("deep_research", "deep-researcher", false);

    private final String code;
    private final String agentId;
    private final boolean mvpEnabled;

    AgentModeEnum(String code, String agentId, boolean mvpEnabled) {
        this.code = code;
        this.agentId = agentId;
        this.mvpEnabled = mvpEnabled;
    }

    public String getCode() {
        return code;
    }

    public String getAgentId() {
        return agentId;
    }

    public boolean isMvpEnabled() {
        return mvpEnabled;
    }

    public boolean matches(String value) {
        return value != null && code.equalsIgnoreCase(value.trim());
    }

    /**
     * 判断当前模式是否允许单向升级派生至目标模式：
     * 仅允许从 {@code chat} 升级至 {@code web_app} 或 {@code ppt}；
     * {@code web_app} 与 {@code ppt} 之间不可互转，亦不可降级回退至 {@code chat}。
     *
     * @param target 目标交互模式枚举
     * @return 允许升级派生返回 {@code true}
     */
    public boolean canPromoteTo(AgentModeEnum target) {
        return this == CHAT && (target == WEB_APP || target == PPT);
    }

    /**
     * 根据协议编码解析对应的会话模式枚举。
     *
     * @param raw 模式编码字符串
     * @return 匹配的模式枚举
     */
    public static Optional<AgentModeEnum> fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (AgentModeEnum mode : values()) {
            if (mode.code.equals(normalized)) {
                return Optional.of(mode);
            }
        }
        return Optional.empty();
    }
}
