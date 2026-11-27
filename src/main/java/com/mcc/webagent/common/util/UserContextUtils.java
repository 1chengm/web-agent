package com.mcc.webagent.common.util;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;

/**
 * 基于 {@link ThreadLocal} 的当前请求用户上下文工具类。
 * 由 {@link com.mcc.webagent.config.AuthTokenInterceptor} 在请求入口写入并在请求完成后统一清理，
 * 严禁在异步线程池中直接透传依赖该上下文。
 *
 * @author web-agent
 * @since 2026-11-27
 */
public final class UserContextUtils {

    private static final ThreadLocal<Long> USER_ID_HOLDER = new ThreadLocal<>();

    private UserContextUtils() {
    }

    /**
     * 绑定当前请求线程的用户主键 ID。
     *
     * @param userId 用户主键 ID
     */
    public static void setUserId(Long userId) {
        USER_ID_HOLDER.set(userId);
    }

    /**
     * 获取当前请求线程绑定的用户主键 ID（未认证时返回 {@code null}）。
     *
     * @return 用户主键 ID，可能为 {@code null}
     */
    public static Long getUserId() {
        return USER_ID_HOLDER.get();
    }

    /**
     * 获取当前请求线程绑定的用户主键 ID；未绑定时抛出 401 未认证业务异常。
     *
     * @return 非空的用户主键 ID
     * @throws BusinessException 当前线程未绑定有效用户时抛出 {@link ErrorCodeEnum#UNAUTHORIZED}
     */
    public static Long requireUserId() {
        Long userId = USER_ID_HOLDER.get();
        if (userId == null) {
            throw BusinessException.of(ErrorCodeEnum.UNAUTHORIZED);
        }
        return userId;
    }

    /**
     * 清理当前线程绑定的用户上下文，防止 Servlet 线程池复用导致上下文串号。
     */
    public static void clear() {
        USER_ID_HOLDER.remove();
    }
}
