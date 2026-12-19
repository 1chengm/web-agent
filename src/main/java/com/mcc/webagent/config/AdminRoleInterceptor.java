package com.mcc.webagent.config;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.RoleCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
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
 * 管理员 RBAC 权限拦截器：拦截 {@code /api/admin/**} 请求，
 * 在 {@link AuthTokenInterceptor} 解析出当前用户后实时查库校验 {@code ADMIN} 角色，
 * 保证撤权即时生效，不受 7 天无状态 JWT 有效期影响。
 *
 * @author web-agent
 * @since 2026-12-19
 */
@Component
@RequiredArgsConstructor
public class AdminRoleInterceptor implements HandlerInterceptor {

    private final UserAccountManager userAccountManager;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (HttpMethod.OPTIONS.matches(request.getMethod())
                || request.getDispatcherType() != DispatcherType.REQUEST) {
            return true;
        }
        Long userId = UserContextUtils.requireUserId();
        if (!userAccountManager.hasRole(userId, RoleCodeEnum.ADMIN)) {
            throw BusinessException.of(ErrorCodeEnum.FORBIDDEN, "需要管理员权限");
        }
        return true;
    }
}
