package com.mcc.webagent.common.exception;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import org.springframework.http.HttpStatus;

import java.util.Collections;
import java.util.List;

/**
 * 统一业务异常类，关联 5 位数字业务错误码枚举 {@link ErrorCodeEnum}。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public class BusinessException extends RuntimeException {

    /**
     * 业务错误码枚举。
     */
    private final ErrorCodeEnum errorCode;

    /**
     * 可选明细列表（如构建产物校验错误列表）。
     */
    private final List<String> details;

    public BusinessException(ErrorCodeEnum errorCode, String message) {
        this(errorCode, message, null, Collections.emptyList());
    }

    public BusinessException(ErrorCodeEnum errorCode, String message, Throwable cause) {
        this(errorCode, message, cause, Collections.emptyList());
    }

    public BusinessException(ErrorCodeEnum errorCode, String message, List<String> details) {
        this(errorCode, message, null, details);
    }

    private BusinessException(ErrorCodeEnum errorCode, String message, Throwable cause, List<String> details) {
        super(message != null ? message : errorCode.getDefaultMessage(), cause);
        this.errorCode = errorCode;
        this.details = details != null ? List.copyOf(details) : Collections.emptyList();
    }

    public ErrorCodeEnum getErrorCode() {
        return errorCode;
    }

    public HttpStatus getStatus() {
        return errorCode.getHttpStatus();
    }

    public int getCode() {
        return errorCode.getCode();
    }

    public List<String> getDetails() {
        return details;
    }

    public static BusinessException of(ErrorCodeEnum errorCode) {
        return new BusinessException(errorCode, errorCode.getDefaultMessage());
    }

    public static BusinessException of(ErrorCodeEnum errorCode, String message) {
        return new BusinessException(errorCode, message);
    }

    public static BusinessException of(ErrorCodeEnum errorCode, String message, Throwable cause) {
        return new BusinessException(errorCode, message, cause);
    }

    public static BusinessException of(ErrorCodeEnum errorCode, String message, List<String> details) {
        return new BusinessException(errorCode, message, details);
    }

    public static BusinessException badRequest(String message) {
        return new BusinessException(ErrorCodeEnum.INVALID_PARAM, message);
    }

    public static BusinessException unauthorized(String message) {
        return new BusinessException(ErrorCodeEnum.UNAUTHORIZED, message);
    }

    public static BusinessException forbidden(String message) {
        return new BusinessException(ErrorCodeEnum.FORBIDDEN, message);
    }

    public static BusinessException notFound(String message) {
        return new BusinessException(ErrorCodeEnum.NOT_FOUND, message);
    }

    public static BusinessException conflict(ErrorCodeEnum errorCode, String message) {
        return new BusinessException(errorCode, message);
    }

    public static BusinessException notImplemented(String message) {
        return new BusinessException(ErrorCodeEnum.NOT_IMPLEMENTED, message);
    }
}
