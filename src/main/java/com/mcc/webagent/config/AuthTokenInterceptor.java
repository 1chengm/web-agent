package com.mcc.webagent.config;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.manager.UserAccountManager;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 纯无状态 JWT 认证拦截器。
 * 拦截受保护的 {@code /api/**} 请求，校验 Bearer 或 Cookie 中的 JWT 令牌并将 {@code userId} 写入 {@link UserContextUtils}；
 * 令牌缺失或非法时直接抛出 {@link BusinessException}（{@link ErrorCodeEnum#UNAUTHORIZED}），由全局异常处理器返回 401。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Component
@RequiredArgsConstructor
public class AuthTokenInterceptor implements HandlerInterceptor {

    private final JwtUtils jwtUtils;
    private final UserAccountManager userAccountManager;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (HttpMethod.OPTIONS.matches(request.getMethod())
                || request.getDispatcherType() != DispatcherType.REQUEST) {
            return true;
        }
        String token = jwtUtils.extractToken(request);
        Long userId = jwtUtils.parseUserId(token)
                .orElseThrow(() -> BusinessException.of(ErrorCodeEnum.UNAUTHORIZED));
        // 实时校验账号活跃态，确保管理员禁用账号后既有 JWT 立即失效
        userAccountManager.findActiveUserById(userId);
        UserContextUtils.setUserId(userId);
        return true;
    }

    @Override
    public void afterCompletion(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler,
            Exception ex) {
        UserContextUtils.clear();
    }
}
