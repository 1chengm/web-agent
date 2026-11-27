package com.mcc.webagent.common.enums;

import org.springframework.http.HttpStatus;

/**
 * 统一 5 位数字业务错误码枚举：
 * <ul>
 *   <li>{@code 0}：成功</li>
 *   <li>{@code 10xxx}：通用参数与资源错误</li>
 *   <li>{@code 20xxx}：用户与认证鉴权错误</li>
 *   <li>{@code 30xxx}：对话与站点业务错误</li>
 *   <li>{@code 40xxx}：通用文件与存储业务错误</li>
 *   <li>{@code 50xxx}：服务端与第三方依赖错误</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum ErrorCodeEnum {

    /**
     * 请求成功。
     */
    OK(0, HttpStatus.OK, "OK"),

    // ==================== 10xxx 通用参数与资源错误 ====================

    /**
     * 请求参数校验失败或请求体 JSON 非法。
     */
    INVALID_PARAM(10001, HttpStatus.BAD_REQUEST, "Invalid request parameter"),

    /**
     * 缺少必填请求参数。
     */
    MISSING_PARAM(10002, HttpStatus.BAD_REQUEST, "Missing required parameter"),

    /**
     * 目标资源不存在。
     */
    NOT_FOUND(10003, HttpStatus.NOT_FOUND, "Resource not found"),

    /**
     * 通用资源唯一性冲突。
     */
    RESOURCE_CONFLICT(10004, HttpStatus.CONFLICT, "Resource conflict"),

    /**
     * 目标接口不支持当前 HTTP 方法。
     */
    METHOD_NOT_ALLOWED(10005, HttpStatus.METHOD_NOT_ALLOWED, "Method not allowed"),

    /**
     * 请求频次或并发配额超限。
     */
    TOO_MANY_REQUESTS(10006, HttpStatus.TOO_MANY_REQUESTS, "Too many requests"),

    /**
     * 预留里程碑能力尚未开放实现。
     */
    NOT_IMPLEMENTED(10007, HttpStatus.NOT_IMPLEMENTED, "Feature not yet implemented"),

    // ==================== 20xxx 用户与认证鉴权错误 ====================

    /**
     * 未认证或令牌/会话失效。
     */
    UNAUTHORIZED(20001, HttpStatus.UNAUTHORIZED, "Unauthorized"),

    /**
     * 已认证用户无权访问目标资源。
     */
    FORBIDDEN(20002, HttpStatus.FORBIDDEN, "Forbidden"),

    /**
     * 缺少或非法的认证凭据。
     */
    INVALID_CREDENTIALS(20003, HttpStatus.BAD_REQUEST, "Username and password are required"),

    /**
     * 注册或改名时用户名已存在。
     */
    USERNAME_EXISTS(20004, HttpStatus.CONFLICT, "Username already exists"),

    /**
     * 用户名长度或格式不合法。
     */
    INVALID_USERNAME(20005, HttpStatus.BAD_REQUEST, "Username must be 1-64 characters"),

    /**
     * 密码长度或格式不合法。
     */
    INVALID_PASSWORD(20006, HttpStatus.BAD_REQUEST, "Password must be 1-128 characters"),

    // ==================== 30xxx 对话与站点业务错误 ====================

    /**
     * 当前会话已有运行中的对话轮次。
     */
    TURN_ACTIVE_CONFLICT(30001, HttpStatus.CONFLICT, "A turn is already running in this conversation"),

    /**
     * 站点构建产物安全或路径校验未通过。
     */
    SITE_DIST_INVALID(30002, HttpStatus.BAD_REQUEST, "Site build artifact validation failed"),

    // ==================== 40xxx 通用文件与存储业务错误 ====================

    /**
     * 文件类型或扩展名不受支持。
     */
    FILE_TYPE_NOT_SUPPORTED(40001, HttpStatus.BAD_REQUEST, "Unsupported file type"),

    /**
     * 单文件体积超过场景限制。
     */
    FILE_SIZE_EXCEEDED(40002, HttpStatus.BAD_REQUEST, "File size exceeds limit"),

    /**
     * 批量上传文件数量超过单次上限。
     */
    FILE_BATCH_LIMIT_EXCEEDED(40003, HttpStatus.BAD_REQUEST, "Too many files in batch upload"),

    /**
     * 目标文件不存在或对象键非法。
     */
    FILE_NOT_FOUND(40004, HttpStatus.NOT_FOUND, "File not found"),

    // ==================== 50xxx 服务端与第三方依赖错误 ====================

    /**
     * 系统内部执行错误。
     */
    SYSTEM_ERROR(50001, HttpStatus.INTERNAL_SERVER_ERROR, "Internal server error"),

    /**
     * 对象存储（MinIO）未配置或暂不可用。
     */
    STORAGE_UNAVAILABLE(50002, HttpStatus.SERVICE_UNAVAILABLE, "Object storage is not available"),

    /**
     * 第三方服务调用异常（大模型 API、MinIO、Docker 等）。
     */
    THIRD_PARTY_ERROR(50003, HttpStatus.BAD_GATEWAY, "Third-party service error");

    private final int code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;

    ErrorCodeEnum(int code, HttpStatus httpStatus, String defaultMessage) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }

    public int getCode() {
        return code;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }

    public String getDefaultMessage() {
        return defaultMessage;
    }
}
