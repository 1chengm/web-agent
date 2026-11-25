package com.mcc.webagent.auth;

import com.mcc.webagent.auth.dto.LoginRequestDTO;
import com.mcc.webagent.auth.dto.RegisterRequestDTO;
import com.mcc.webagent.auth.vo.LoginVO;
import com.mcc.webagent.auth.vo.RegisterVO;
import com.mcc.webagent.auth.vo.UserVO;
import com.mcc.webagent.common.ApiException;
import com.mcc.webagent.common.constant.HttpHeaderConsts;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 用户认证 REST 控制器，提供注册、登录、登出及当前登录态查询接口。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final JwtService jwtService;
    private final UserService userService;

    public AuthController(AuthService authService, JwtService jwtService, UserService userService) {
        this.authService = authService;
        this.jwtService = jwtService;
        this.userService = userService;
    }

    /**
     * 注册新账号。
     */
    @PostMapping("/register")
    public ResponseEntity<RegisterVO> register(@RequestBody(required = false) RegisterRequestDTO request) {
        RegisterVO response = authService.register(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /**
     * 账号登录并下发 HttpOnly 认证 Cookie。
     */
    @PostMapping("/login")
    public ResponseEntity<LoginVO> login(@RequestBody(required = false) LoginRequestDTO request) {
        AuthService.LoginResult result = authService.login(request);
        ResponseCookie cookie = jwtService.buildAuthCookie(
                result.issuedToken().token(),
                result.issuedToken().ttlSeconds());
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(result.response());
    }

    /**
     * 退出登录，吊销 Redis 会话并清除认证 Cookie。
     */
    @PostMapping("/logout")
    public ResponseEntity<Map<String, Object>> logout(HttpServletRequest request) {
        String bearer = extractBearerToken(request);
        String cookieToken = JwtAuthenticationFilter.extractCookieToken(request, jwtService.getCookieName());
        authService.logout(bearer, cookieToken);

        ResponseCookie clearCookie = jwtService.buildClearCookie();
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, clearCookie.toString())
                .body(Map.of("ok", Boolean.TRUE));
    }

    /**
     * 查询当前已认证用户信息。
     */
    @GetMapping("/me")
    public ResponseEntity<UserVO> me(@AuthenticationPrincipal AuthenticatedUser user) {
        if (user == null) {
            throw ApiException.unauthorized("Unauthorized");
        }
        return ResponseEntity.ok(userService.getUser(user.id()));
    }

    /**
     * 从 Authorization 请求头中提取 Bearer JWT。
     */
    private static String extractBearerToken(HttpServletRequest request) {
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        int prefixLen = HttpHeaderConsts.BEARER_PREFIX.length();
        if (authHeader != null && authHeader.regionMatches(true, 0, HttpHeaderConsts.BEARER_PREFIX, 0, prefixLen)) {
            return authHeader.substring(prefixLen).trim();
        }
        return null;
    }
}
