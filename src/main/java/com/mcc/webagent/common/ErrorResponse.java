package com.mcc.webagent.common;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 标准 REST 错误响应体，返回 5 位宏观错误码与用户可读错误信息。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ErrorResponse {

    /**
     * 五位标准错误码（如 A0400、B0001）。
     */
    private String code;

    /**
     * 面向调用方的错误提示信息。
     */
    private String message;

    /**
     * 基于错误码枚举构造标准错误响应对象。
     *
     * @param errorCode 错误码枚举
     * @param message   自定义提示文案（为空时取默认文案）
     * @return 错误响应对象
     */
    public static ErrorResponse of(ErrorCodeEnum errorCode, String message) {
        return new ErrorResponse(errorCode.getCode(), message != null ? message : errorCode.getDefaultMessage());
    }
}
