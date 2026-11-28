package com.mcc.webagent.common.enums;

/**
 * SSE 非全局事件与工具审计日志的来源智能体标识枚举。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum EventSourceEnum {

    /**
     * 主对话智能体（{@code chat} 或 {@code web-app}）。
     */
    MAIN("main"),

    /**
     * 隔离 Docker 构建子运行时（{@code web-builder}）。
     */
    WEB_BUILDER("web-builder"),

    /**
     * PPT 演示文稿生成智能体（{@code ppt-maker}）。
     */
    PPT_MAKER("ppt-maker");

    private final String code;

    EventSourceEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public boolean matches(String value) {
        return code.equals(value);
    }
}
