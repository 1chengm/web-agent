package com.mcc.webagent.config;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Spring MVC 拦截器注册配置类。
 * 对所有 {@code /api/**} 接口启用无状态 JWT 鉴权拦截器，并显式放行用户认证公开接口及公开文件只读接口。
 *
 * @author web-agent
 * @since 2026-11-27
 */
@Configuration
@RequiredArgsConstructor
public class WebMvcConfig implements WebMvcConfigurer {

    private final AuthTokenInterceptor authTokenInterceptor;
    private final AdminRoleInterceptor adminRoleInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authTokenInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        "/api/users/email/code",
                        "/api/users/register",
                        "/api/users/login",
                        "/api/users/login/email-code",
                        "/api/users/password/reset",
                        "/api/users/logout",
                        "/api/users/oauth/*/authorize",
                        "/api/users/oauth/*/callback",
                        "/api/files/view/**",
                        "/api/artifacts/*/public-download/**");

        registry.addInterceptor(adminRoleInterceptor)
                .addPathPatterns(
                        "/api/admin/**",
                        "/api/skills/**",
                        "/api/users",
                        "/api/users/status",
                        "/api/quotas/tier",
                        "/api/quotas/grant",
                        "/api/quotas/ledger")
                .excludePathPatterns("/api/skills/available");
    }
}
