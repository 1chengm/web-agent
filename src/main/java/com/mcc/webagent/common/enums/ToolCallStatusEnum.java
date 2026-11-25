package com.mcc.webagent.common.enums;

import io.agentscope.core.message.ToolResultState;

/**
 * 工具调用执行状态枚举，同时映射前端 SSE 协议值与数据库 {@code tool_call_log.status} 审计值。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum ToolCallStatusEnum {

    /**
     * 工具执行中。
     */
    RUNNING("running", "RUNNING"),

    /**
     * 工具执行成功。
     */
    SUCCESS("success", "SUCCESS"),

    /**
     * 工具执行失败。
     */
    ERROR("error", "ERROR"),

    /**
     * 工具执行超时。
     */
    TIMEOUT("timeout", "TIMEOUT"),

    /**
     * 工具执行因用户请求停止而被中断。
     */
    INTERRUPTED("interrupted", "ERROR");

    private final String wireCode;
    private final String auditCode;

    ToolCallStatusEnum(String wireCode, String auditCode) {
        this.wireCode = wireCode;
        this.auditCode = auditCode;
    }

    public String getWireCode() {
        return wireCode;
    }

    public String getAuditCode() {
        return auditCode;
    }

    /**
     * 将 AgentScope {@link ToolResultState} 转换为内部统一工具调用状态枚举。
     *
     * @param state AgentScope 工具结果状态
     * @return 对应的工具调用状态枚举
     */
    public static ToolCallStatusEnum fromAgentScopeState(ToolResultState state) {
        if (state == null || state == ToolResultState.SUCCESS) {
            return SUCCESS;
        }
        if (state == ToolResultState.INTERRUPTED) {
            return INTERRUPTED;
        }
        return ERROR;
    }
}
