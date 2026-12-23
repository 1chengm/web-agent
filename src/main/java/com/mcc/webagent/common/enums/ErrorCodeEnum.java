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
    INVALID_CREDENTIALS(20003, HttpStatus.BAD_REQUEST, "账号和密码不能为空"),

    /**
     * 注册或绑定时邮箱已被占用。
     */
    EMAIL_EXISTS(20004, HttpStatus.CONFLICT, "该邮箱已被注册"),

    /**
     * 邮箱格式或长度不合法。
     */
    INVALID_EMAIL(20005, HttpStatus.BAD_REQUEST, "邮箱格式不正确"),

    /**
     * 密码长度或格式不合法。
     */
    INVALID_PASSWORD(20006, HttpStatus.BAD_REQUEST, "密码长度须为 6-128 个字符"),

    /**
     * 昵称长度或格式不合法。
     */
    INVALID_NICKNAME(20007, HttpStatus.BAD_REQUEST, "昵称长度须为 1-64 个字符"),

    /**
     * 目标邮箱或用户不存在。
     */
    USER_NOT_FOUND(20008, HttpStatus.NOT_FOUND, "该邮箱尚未注册"),

    /**
     * 用户账号已被禁用。
     */
    USER_DISABLED(20009, HttpStatus.FORBIDDEN, "账号已被禁用"),

    /**
     * 邮箱验证码处于发送冷却期内。
     */
    EMAIL_CODE_COOLDOWN(20010, HttpStatus.TOO_MANY_REQUESTS, "验证码发送过于频繁，请稍后再试"),

    /**
     * 邮箱或 IP 今日验证码发送次数超限。
     */
    EMAIL_CODE_LIMIT_EXCEEDED(20011, HttpStatus.TOO_MANY_REQUESTS, "今日验证码发送次数已达上限"),

    /**
     * 邮箱验证码不存在、已过期或不匹配。
     */
    EMAIL_CODE_INVALID(20012, HttpStatus.BAD_REQUEST, "验证码错误或已过期"),

    /**
     * 邮箱验证码连续输错次数超限已被作废。
     */
    EMAIL_CODE_TOO_MANY_ATTEMPTS(20013, HttpStatus.TOO_MANY_REQUESTS, "验证码错误次数过多，请重新获取"),

    /**
     * 第三方 OAuth 渠道不支持或未启用。
     */
    OAUTH_PROVIDER_UNSUPPORTED(20014, HttpStatus.BAD_REQUEST, "不支持或未启用的第三方登录渠道"),

    /**
     * OAuth 一次性 state 不存在、已过期或渠道不匹配。
     */
    OAUTH_STATE_INVALID(20015, HttpStatus.BAD_REQUEST, "无效或已过期的授权状态"),

    /**
     * 第三方 OAuth 身份绑定或合并冲突。
     */
    OAUTH_IDENTITY_CONFLICT(20016, HttpStatus.CONFLICT, "第三方账号绑定冲突"),

    /**
     * 解绑第三方账号后将导致用户失去全部可登录凭据。
     */
    OAUTH_UNBIND_LOCKOUT(20017, HttpStatus.BAD_REQUEST, "解绑后将无法登录，请先绑定并验证邮箱或其他第三方账号"),

    /**
     * IM 渠道不受支持或未启用。
     */
    CHANNEL_UNSUPPORTED(20018, HttpStatus.BAD_REQUEST, "不支持或未启用的 IM 渠道"),

    /**
     * IM 渠道反向绑定码无效或已过期。
     */
    CHANNEL_BIND_CODE_INVALID(20019, HttpStatus.BAD_REQUEST, "绑定码无效或已过期，请在 Epsilon 个人中心重新获取"),

    // ==================== 30xxx 对话与站点业务错误 ====================

    /**
     * 当前会话已有运行中的对话轮次。
     */
    TURN_ACTIVE_CONFLICT(30001, HttpStatus.CONFLICT, "A turn is already running in this conversation"),

    /**
     * 站点构建产物安全或路径校验未通过。
     */
    SITE_DIST_INVALID(30002, HttpStatus.BAD_REQUEST, "Site build artifact validation failed"),

    /**
     * 平台免费 Token 配额不足。
     */
    QUOTA_INSUFFICIENT(30003, HttpStatus.PAYMENT_REQUIRED, "平台免费 Token 配额已用尽，可在设置中配置自有模型 API Key 继续使用"),

    /**
     * 自定义模型供应商 URL 不合法或命中 SSRF 安全拦截。
     */
    PROVIDER_URL_INVALID(30004, HttpStatus.BAD_REQUEST, "模型供应商 API 地址不合法或命中内网安全拦截"),

    /**
     * 自定义模型供应商数量超过单用户上限。
     */
    PROVIDER_LIMIT_EXCEEDED(30005, HttpStatus.BAD_REQUEST, "自定义模型供应商数量已达上限"),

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

    /**
     * 产物公开下载链接的 HMAC 签名无效或已过期。
     */
    ARTIFACT_DOWNLOAD_SIGN_INVALID(40005, HttpStatus.FORBIDDEN, "下载链接签名无效或已过期"),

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
    THIRD_PARTY_ERROR(50003, HttpStatus.BAD_GATEWAY, "Third-party service error"),

    /**
     * 邮件发信服务调用失败。
     */
    MAIL_SEND_FAILED(50004, HttpStatus.BAD_GATEWAY, "邮件发送失败，请稍后重试"),

    /**
     * 模型供应商连通性检测失败。
     */
    PROVIDER_CONNECT_FAILED(50005, HttpStatus.BAD_GATEWAY, "模型供应商连通性检测失败");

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
