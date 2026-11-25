package com.mcc.webagent.common.enums;

/**
 * 对外暴露的 9 种标准 SSE 事件帧类型枚举（与内部 AgentScope 事件严格解耦）。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum SseEventTypeEnum {

    /**
     * 每轮次首帧，携带 turnId、conversationId 与 mode。
     */
    TURN_START("turn_start"),

    /**
     * 阶段状态与进度提示帧。
     */
    STATUS("status"),

    /**
     * 思考推理过程增量帧。
     */
    THINKING_DELTA("thinking_delta"),

    /**
     * 工具调用开始帧。
     */
    TOOL_START("tool_start"),

    /**
     * 工具调用完成结果帧。
     */
    TOOL_RESULT("tool_result"),

    /**
     * 助手正文回复增量帧。
     */
    TEXT_DELTA("text_delta"),

    /**
     * 画布产物生成中/就绪/失败更新帧。
     */
    ARTIFACT_UPDATE("artifact_update"),

    /**
     * 含按模型槽位拆分明细的 Token 用量汇总帧。
     */
    USAGE("usage"),

    /**
     * 轮次终结帧，携带持久化 messageId 与 finishReason。
     */
    TURN_END("turn_end");

    private final String code;

    SseEventTypeEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public boolean matches(String value) {
        return code.equals(value);
    }
}
