package com.mcc.webagent.common.enums;

/**
 * 助手轮次结束原因枚举，用于 {@code chat_message.finish_reason} 与 SSE {@code turn_end} 帧。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum FinishReasonEnum {

    /**
     * 正常推理与执行完成。
     */
    STOP("stop"),

    /**
     * 用户主动请求停止而中断。
     */
    INTERRUPTED("interrupted"),

    /**
     * 因执行异常而终止。
     */
    ERROR("error");

    private final String code;

    FinishReasonEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
