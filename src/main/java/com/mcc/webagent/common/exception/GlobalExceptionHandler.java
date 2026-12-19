package com.mcc.webagent.common.exception;

import lombok.extern.slf4j.Slf4j;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.result.Result;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局 REST 异常处理器，将业务异常、参数异常及未捕获异常统一转换为 {@link Result}。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {


    /**
     * 处理统一业务异常。
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Result<Void>> handleBusinessException(BusinessException ex) {
        if (ex.getStatus().is5xxServerError()) {
            log.error("服务端业务异常, code={}, message={}", ex.getCode(), ex.getMessage(), ex);
        } else {
            log.warn("客户端请求异常, code={}, message={}", ex.getCode(), ex.getMessage());
        }
        return ResponseEntity.status(ex.getStatus())
                .body(Result.fail(ex.getErrorCode(), ex.getMessage()));
    }

    /**
     * 处理请求体 Bean Validation（{@code @Valid} / {@code @Validated}）校验失败异常。
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<Void>> handleMethodArgumentNotValid(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> fe.getDefaultMessage() != null ? fe.getDefaultMessage() : (fe.getField() + " 参数非法"))
                .findFirst()
                .orElse("请求参数校验失败");
        log.warn("请求体参数校验失败: {}", message);
        return ResponseEntity.status(ErrorCodeEnum.INVALID_PARAM.getHttpStatus())
                .body(Result.fail(ErrorCodeEnum.INVALID_PARAM, message));
    }

    /**
     * 处理请求体反序列化失败异常。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Void>> handleUnreadableBody(HttpMessageNotReadableException ex) {
        log.warn("请求体格式非法: {}", ex.getMessage());
        return ResponseEntity.status(ErrorCodeEnum.INVALID_PARAM.getHttpStatus())
                .body(Result.fail(ErrorCodeEnum.INVALID_PARAM, "Malformed request payload"));
    }

    /**
     * 处理请求参数类型不匹配异常。
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Result<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        log.warn("请求参数类型错误, param={}", ex.getName());
        return ResponseEntity.status(ErrorCodeEnum.INVALID_PARAM.getHttpStatus())
                .body(Result.fail(ErrorCodeEnum.INVALID_PARAM, "Invalid parameter: " + ex.getName()));
    }

    /**
     * 处理缺少必填查询参数异常。
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Result<Void>> handleMissingParam(MissingServletRequestParameterException ex) {
        log.warn("缺少必填请求参数, param={}", ex.getParameterName());
        return ResponseEntity.status(ErrorCodeEnum.MISSING_PARAM.getHttpStatus())
                .body(Result.fail(
                        ErrorCodeEnum.MISSING_PARAM, "Missing required parameter: " + ex.getParameterName()));
    }

    /**
     * 处理上传文件超过 Servlet 容器体积上限异常。
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Result<Void>> handleMaxUploadSize(MaxUploadSizeExceededException ex) {
        log.warn("上传文件超过容器限制: {}", ex.getMessage());
        return ResponseEntity.status(ErrorCodeEnum.FILE_SIZE_EXCEEDED.getHttpStatus())
                .body(Result.fail(ErrorCodeEnum.FILE_SIZE_EXCEEDED));
    }

    /**
     * 处理非法参数异常。
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Result<Void>> handleIllegalArgument(IllegalArgumentException ex) {
        log.warn("非法参数: {}", ex.getMessage());
        return ResponseEntity.status(ErrorCodeEnum.INVALID_PARAM.getHttpStatus())
                .body(Result.fail(ErrorCodeEnum.INVALID_PARAM, ex.getMessage()));
    }

    /**
     * 处理数据库唯一索引冲突异常。
     */
    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<Result<Void>> handleDuplicateKey(DuplicateKeyException ex) {
        log.warn("数据库唯一约束冲突: {}", ex.getMessage());
        return ResponseEntity.status(ErrorCodeEnum.RESOURCE_CONFLICT.getHttpStatus())
                .body(Result.fail(ErrorCodeEnum.RESOURCE_CONFLICT, "Resource conflict"));
    }

    /**
     * 处理不支持的 HTTP 方法异常。
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Result<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        log.warn("不支持的 HTTP 请求方法: {}", ex.getMethod());
        return ResponseEntity.status(ErrorCodeEnum.METHOD_NOT_ALLOWED.getHttpStatus())
                .body(Result.fail(ErrorCodeEnum.METHOD_NOT_ALLOWED, ex.getMessage()));
    }

    /**
     * 处理未命中路由资源异常。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Result<Void>> handleNoResource(NoResourceFoundException ex) {
        return ResponseEntity.status(ErrorCodeEnum.NOT_FOUND.getHttpStatus())
                .body(Result.fail(ErrorCodeEnum.NOT_FOUND, "Resource not found"));
    }

    /**
     * 忽略客户端主动断开 SSE/异步连接产生的超时与不可写异常。
     */
    @ExceptionHandler({AsyncRequestNotUsableException.class, AsyncRequestTimeoutException.class})
    public void handleAsyncDisconnect(Exception ex) {
        if (log.isDebugEnabled()) {
            log.debug("异步/SSE 连接已关闭: {}", ex.getMessage());
        }
    }

    /**
     * 兜底处理未预期的服务端异常，避免泄露内部堆栈。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleUnexpected(Exception ex) {
        log.error("未处理的系统异常: {}", ex.getMessage(), ex);
        return ResponseEntity.status(ErrorCodeEnum.SYSTEM_ERROR.getHttpStatus())
                .body(Result.fail(ErrorCodeEnum.SYSTEM_ERROR));
    }
}
