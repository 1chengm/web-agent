package com.mcc.webagent.auth;

import com.mcc.webagent.common.constant.HttpHeaderConsts;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/**
 * 统一 JWT 鉴权过滤器。
 * 优先解析 {@code Authorization: Bearer <JWT>} 请求头，缺失时回退至 {@code access_token} Cookie，
 * 并同时校验 JWT 签名与 Redis 活跃会话。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    /**
     * 默认已认证用户角色权限标识。
     */
    private static final String ROLE_USER = "ROLE_USER";

    private final JwtService jwtService;

    public JwtAuthenticationFilter(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        String token = resolveToken(request);
        if (token != null) {
            Optional<AuthenticatedUser> userOpt = jwtService.verifyAndLoadSession(token);
            if (userOpt.isPresent()) {
                AuthenticatedUser user = userOpt.get();
                UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                        user,
                        token,
                        List.of(new SimpleGrantedAuthority(ROLE_USER)));
                SecurityContextHolder.getContext().setAuthentication(auth);
            } else {
                SecurityContextHolder.clearContext();
            }
        }

        filterChain.doFilter(request, response);
    }

    /**
     * 从 HTTP 请求的 Cookie 数组中提取指定名称的认证令牌。
     *
     * @param request    HTTP 请求对象
     * @param cookieName 认证 Cookie 名称
     * @return 去除首尾空白后的令牌字符串，不存在时返回 {@code null}
     */
    public static String extractCookieToken(HttpServletRequest request, String cookieName) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (cookieName.equals(cookie.getName())) {
                String value = cookie.getValue();
                if (value != null && !value.isBlank()) {
                    return value.trim();
                }
            }
        }
        return null;
    }

    /**
     * 按 Bearer 优先、Cookie 兜底的顺序解析请求携带的令牌。
     */
    private String resolveToken(HttpServletRequest request) {
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        int prefixLen = HttpHeaderConsts.BEARER_PREFIX.length();
        if (authHeader != null && authHeader.regionMatches(true, 0, HttpHeaderConsts.BEARER_PREFIX, 0, prefixLen)) {
            String bearerToken = authHeader.substring(prefixLen).trim();
            return bearerToken.isEmpty() ? null : bearerToken;
        }
        return extractCookieToken(request, jwtService.getCookieName());
    }
}
