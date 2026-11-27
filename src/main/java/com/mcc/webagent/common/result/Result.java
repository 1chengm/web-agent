package com.mcc.webagent.common.result;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 统一 RESTful 接口响应封装体：{@code { success, code, message, data }}。
 *
 * @param <T> 响应业务数据类型
 * @author web-agent
 * @since 2026-11-27
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class Result<T> {

    /**
     * 请求是否处理成功。
     */
    private boolean success;

    /**
     * 业务状态码（{@code 0} 表示成功，5 位数字表示错误码）。
     */
    private int code;

    /**
     * 面向调用方的提示信息。
     */
    private String message;

    /**
     * 业务响应数据载荷。
     */
    private T data;

    /**
     * 构造无数据的成功响应。
     */
    public static Result<Void> ok() {
        return new Result<>(true, ErrorCodeEnum.OK.getCode(), ErrorCodeEnum.OK.getDefaultMessage(), null);
    }

    /**
     * 构造携带业务数据的成功响应。
     *
     * @param data 业务数据
     * @param <T>  数据类型
     * @return 成功响应体
     */
    public static <T> Result<T> ok(T data) {
        return new Result<>(true, ErrorCodeEnum.OK.getCode(), ErrorCodeEnum.OK.getDefaultMessage(), data);
    }

    /**
     * 使用错误码枚举默认文案构造失败响应。
     *
     * @param errorCode 错误码枚举
     * @return 失败响应体
     */
    public static Result<Void> fail(ErrorCodeEnum errorCode) {
        return new Result<>(false, errorCode.getCode(), errorCode.getDefaultMessage(), null);
    }

    /**
     * 使用错误码枚举与自定义提示文案构造失败响应。
     *
     * @param errorCode 错误码枚举
     * @param message   自定义提示文案（为空时回退至默认文案）
     * @return 失败响应体
     */
    public static Result<Void> fail(ErrorCodeEnum errorCode, String message) {
        String resolvedMessage = (message != null && !message.isBlank()) ? message : errorCode.getDefaultMessage();
        return new Result<>(false, errorCode.getCode(), resolvedMessage, null);
    }
}
