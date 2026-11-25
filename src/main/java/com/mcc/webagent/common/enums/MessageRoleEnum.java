package com.mcc.webagent.common.enums;

/**
 * 聊天消息角色枚举（对应 {@code chat_message.role}）。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum MessageRoleEnum {

    /**
     * 终端用户消息。
     */
    USER("user"),

    /**
     * AI 助手回复消息。
     */
    ASSISTANT("assistant"),

    /**
     * 系统指令消息。
     */
    SYSTEM("system"),

    /**
     * 工具返回结果消息。
     */
    TOOL("tool");

    private final String code;

    MessageRoleEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
