package com.mcc.webagent.common.enums;

import org.springframework.http.HttpStatus;

/**
 * 标准五位错误码枚举（遵循 Java 开发手册错误码规范：A 类客户端错误、B 类系统错误、C 类第三方服务错误）。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum ErrorCodeEnum {

    /**
     * 一切正常。
     */
    OK("00000", HttpStatus.OK, "OK"),

    /**
     * 通用客户端请求错误。
     */
    CLIENT_ERROR("A0001", HttpStatus.BAD_REQUEST, "Client request error"),

    /**
     * 注册时用户名已存在。
     */
    USERNAME_EXISTS("A0111", HttpStatus.CONFLICT, "Username already exists"),

    /**
     * 用户名长度或格式不合法。
     */
    INVALID_USERNAME("A0112", HttpStatus.BAD_REQUEST, "Username must be 1-64 characters"),

    /**
     * 密码长度或格式不合法。
     */
    INVALID_PASSWORD("A0120", HttpStatus.BAD_REQUEST, "Password must be 1-128 characters"),

    /**
     * 头像文件缺失、格式不受支持或超过大小限制。
     */
    INVALID_AVATAR("A0130", HttpStatus.BAD_REQUEST, "Invalid avatar file"),

    /**
     * 缺少或非法的认证凭据。
     */
    INVALID_CREDENTIALS("A0200", HttpStatus.BAD_REQUEST, "Username and password are required"),

    /**
     * 未认证或令牌/会话失效。
     */
    UNAUTHORIZED("A0220", HttpStatus.UNAUTHORIZED, "Unauthorized"),

    /**
     * 已认证用户无权访问目标资源。
     */
    FORBIDDEN("A0301", HttpStatus.FORBIDDEN, "Forbidden"),

    /**
     * 请求参数校验失败或请求体 JSON 非法。
     */
    INVALID_PARAM("A0400", HttpStatus.BAD_REQUEST, "Invalid request parameter"),

    /**
     * 缺少必填请求参数。
     */
    MISSING_PARAM("A0410", HttpStatus.BAD_REQUEST, "Missing required parameter"),

    /**
     * 目标资源不存在。
     */
    NOT_FOUND("A0404", HttpStatus.NOT_FOUND, "Resource not found"),

    /**
     * 目标接口不支持当前 HTTP 方法。
     */
    METHOD_NOT_ALLOWED("A0405", HttpStatus.METHOD_NOT_ALLOWED, "Method not allowed"),

    /**
     * 当前会话已有运行中的对话轮次。
     */
    TURN_ACTIVE_CONFLICT("A0409", HttpStatus.CONFLICT, "A turn is already running in this conversation"),

    /**
     * 通用资源唯一性冲突。
     */
    RESOURCE_CONFLICT("A0419", HttpStatus.CONFLICT, "Resource conflict"),

    /**
     * 请求频次或并发配额超限。
     */
    TOO_MANY_REQUESTS("A0429", HttpStatus.TOO_MANY_REQUESTS, "Too many requests"),

    /**
     * 预留里程碑能力尚未开放实现。
     */
    NOT_IMPLEMENTED("A0501", HttpStatus.NOT_IMPLEMENTED, "Feature not yet implemented"),

    /**
     * 系统内部执行错误。
     */
    SYSTEM_ERROR("B0001", HttpStatus.INTERNAL_SERVER_ERROR, "Internal server error"),

    /**
     * 对象存储（MinIO）未配置或暂不可用。
     */
    STORAGE_UNAVAILABLE("B0503", HttpStatus.SERVICE_UNAVAILABLE, "Object storage is not available"),

    /**
     * 第三方服务调用异常（大模型 API、MinIO、Docker 等）。
     */
    THIRD_PARTY_ERROR("C0001", HttpStatus.BAD_GATEWAY, "Third-party service error");

    private final String code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;

    ErrorCodeEnum(String code, HttpStatus httpStatus, String defaultMessage) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }

    public String getCode() {
        return code;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }

    public String getDefaultMessage() {
        return defaultMessage;
    }
}
