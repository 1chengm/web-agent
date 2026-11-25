package com.mcc.webagent.common;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import org.springframework.http.HttpStatus;

/**
 * 统一业务异常类，关联标准错误码枚举 {@link ErrorCodeEnum}。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public class ApiException extends RuntimeException {

    /**
     * 错误码枚举。
     */
    private final ErrorCodeEnum errorCode;

    /**
     * 构造业务异常。
     *
     * @param errorCode 错误码枚举
     * @param message   错误提示文案（为空时回退为枚举默认提示）
     */
    public ApiException(ErrorCodeEnum errorCode, String message) {
        super(message != null ? message : errorCode.getDefaultMessage());
        this.errorCode = errorCode;
    }

    /**
     * 构造携带根因的业务异常。
     *
     * @param errorCode 错误码枚举
     * @param message   错误提示文案（为空时回退为枚举默认提示）
     * @param cause     原始异常原因
     */
    public ApiException(ErrorCodeEnum errorCode, String message, Throwable cause) {
        super(message != null ? message : errorCode.getDefaultMessage(), cause);
        this.errorCode = errorCode;
    }

    public ErrorCodeEnum getErrorCode() {
        return errorCode;
    }

    public HttpStatus getStatus() {
        return errorCode.getHttpStatus();
    }

    public String getCode() {
        return errorCode.getCode();
    }

    public static ApiException of(ErrorCodeEnum errorCode) {
        return new ApiException(errorCode, errorCode.getDefaultMessage());
    }

    public static ApiException of(ErrorCodeEnum errorCode, String message) {
        return new ApiException(errorCode, message);
    }

    public static ApiException badRequest(String message) {
        return new ApiException(ErrorCodeEnum.INVALID_PARAM, message);
    }

    public static ApiException unauthorized(String message) {
        return new ApiException(ErrorCodeEnum.UNAUTHORIZED, message);
    }

    public static ApiException forbidden(String message) {
        return new ApiException(ErrorCodeEnum.FORBIDDEN, message);
    }

    public static ApiException notFound(String message) {
        return new ApiException(ErrorCodeEnum.NOT_FOUND, message);
    }

    public static ApiException conflict(ErrorCodeEnum errorCode, String message) {
        return new ApiException(errorCode, message);
    }

    public static ApiException notImplemented(String message) {
        return new ApiException(ErrorCodeEnum.NOT_IMPLEMENTED, message);
    }
}
