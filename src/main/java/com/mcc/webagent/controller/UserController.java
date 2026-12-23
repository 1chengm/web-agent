package com.mcc.webagent.controller;

import com.mcc.webagent.common.enums.OAuthActionEnum;
import com.mcc.webagent.common.result.Result;
import com.mcc.webagent.common.util.ClientIpUtils;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.model.param.OAuthCallbackParam;
import com.mcc.webagent.model.param.SendBindEmailCodeParam;
import com.mcc.webagent.model.request.BindEmailRequest;
import com.mcc.webagent.model.request.DeleteDailyMemoryRequest;
import com.mcc.webagent.model.request.EmailCodeLoginRequest;
import com.mcc.webagent.model.request.EmailRegisterRequest;
import com.mcc.webagent.model.request.OAuthCallbackRequest;
import com.mcc.webagent.model.request.PasswordLoginRequest;
import com.mcc.webagent.model.request.ResetPasswordRequest;
import com.mcc.webagent.model.request.SendBindEmailCodeRequest;
import com.mcc.webagent.model.request.SendEmailCodeRequest;
import com.mcc.webagent.model.request.UpdateModelPreferenceRequest;
import com.mcc.webagent.model.request.UpdatePasswordRequest;
import com.mcc.webagent.model.request.UpdateUserMemoryRequest;
import com.mcc.webagent.model.request.UpdateUserRequest;
import com.mcc.webagent.model.request.UpdateUserStatusRequest;
import com.mcc.webagent.model.vo.AuthVO;
import com.mcc.webagent.model.vo.EmailCodeSendVO;
import com.mcc.webagent.model.vo.OAuthAuthorizeVO;
import com.mcc.webagent.model.vo.OAuthCallbackVO;
import com.mcc.webagent.model.vo.UserDailyUsageVO;
import com.mcc.webagent.model.vo.UserMemoryVO;
import com.mcc.webagent.model.vo.UserPageVO;
import com.mcc.webagent.model.vo.UserSummaryVO;
import com.mcc.webagent.model.vo.UserVO;
import com.mcc.webagent.service.OAuthService;
import com.mcc.webagent.service.UserMemoryService;
import com.mcc.webagent.service.UserService;
import com.mcc.webagent.service.UserUsageService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 统一用户认证、邮箱验证码、第三方 OAuth 2.0 及个人资料/长期记忆/用量统计 REST 控制器。
 * 全接口严格遵循 GET/POST + 统一 {@link Result} 约定。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;
    private final OAuthService oauthService;
    private final UserMemoryService userMemoryService;
    private final UserUsageService userUsageService;
    private final JwtUtils jwtUtils;

    // ==================== 公开认证与验证码接口 ====================

    /**
     * 发送公开场景邮箱验证码（{@code REGISTER} / {@code LOGIN} / {@code RESET_PASSWORD}）。
     */
    @PostMapping("/email/code")
    public Result<EmailCodeSendVO> sendEmailCode(
            @RequestBody(required = false) SendEmailCodeRequest request,
            HttpServletRequest httpRequest) {
        String clientIp = ClientIpUtils.extractClientIp(httpRequest);
        return Result.ok(userService.sendPublicEmailCode(request, clientIp));
    }

    /**
     * 邮箱 + 验证码 + 密码注册新账号，自动分配 {@code USER} 角色并签发 JWT 与认证 Cookie。
     */
    @PostMapping("/register")
    public Result<AuthVO> register(
            @RequestBody(required = false) EmailRegisterRequest request,
            HttpServletResponse response) {
        AuthVO auth = userService.register(request);
        response.addHeader(HttpHeaders.SET_COOKIE, jwtUtils.buildAuthCookie(auth.getToken()).toString());
        return Result.ok(auth);
    }

    /**
     * 账号（本期邮箱）+ 密码登录并下发 JWT 与 HttpOnly 认证 Cookie。
     */
    @PostMapping("/login")
    public Result<AuthVO> login(
            @RequestBody(required = false) PasswordLoginRequest request,
            HttpServletResponse response) {
        AuthVO auth = userService.login(request);
        response.addHeader(HttpHeaders.SET_COOKIE, jwtUtils.buildAuthCookie(auth.getToken()).toString());
        return Result.ok(auth);
    }

    /**
     * 邮箱 + 验证码免密登录（未注册邮箱严格返回 404）。
     */
    @PostMapping("/login/email-code")
    public Result<AuthVO> loginByEmailCode(
            @RequestBody(required = false) EmailCodeLoginRequest request,
            HttpServletResponse response) {
        AuthVO auth = userService.loginByEmailCode(request);
        response.addHeader(HttpHeaders.SET_COOKIE, jwtUtils.buildAuthCookie(auth.getToken()).toString());
        return Result.ok(auth);
    }

    /**
     * 忘记密码：通过邮箱验证码重置密码。
     */
    @PostMapping("/password/reset")
    public Result<Void> resetPassword(@RequestBody(required = false) ResetPasswordRequest request) {
        userService.resetPassword(request);
        return Result.ok();
    }

    /**
     * 无状态退出登录并清除浏览器认证 Cookie。
     */
    @PostMapping("/logout")
    public Result<Void> logout(HttpServletResponse response) {
        userService.logout();
        response.addHeader(HttpHeaders.SET_COOKIE, jwtUtils.buildClearCookie().toString());
        return Result.ok();
    }

    // ==================== 第三方 OAuth 2.0 公开入口 ====================

    /**
     * 获取第三方 OAuth 登录授权跳转 URL 及一次性 {@code state}。
     */
    @GetMapping("/oauth/{provider}/authorize")
    public Result<OAuthAuthorizeVO> oauthAuthorize(
            @PathVariable String provider,
            @RequestParam(required = false) String redirect) {
        return Result.ok(oauthService.createLoginAuthorizeUrl(provider, redirect));
    }

    /**
     * 处理第三方 OAuth 回调：仅 {@code LOGIN} 模式签发并下发认证 Cookie；{@code BIND} 模式不下发新 Cookie。
     */
    @PostMapping("/oauth/{provider}/callback")
    public Result<OAuthCallbackVO> oauthCallback(
            @PathVariable String provider,
            @RequestBody(required = false) OAuthCallbackRequest request,
            HttpServletRequest httpRequest,
            HttpServletResponse response) {
        Long currentUserId = jwtUtils.parseUserId(jwtUtils.extractToken(httpRequest)).orElse(null);
        OAuthCallbackParam callbackParam = new OAuthCallbackParam(
                provider,
                request != null ? request.getCode() : null,
                request != null ? request.getState() : null,
                currentUserId);
        OAuthCallbackVO vo = oauthService.handleCallback(callbackParam);
        if (OAuthActionEnum.LOGIN.name().equals(vo.getAction()) && vo.getAuth() != null) {
            response.addHeader(HttpHeaders.SET_COOKIE, jwtUtils.buildAuthCookie(vo.getAuth().getToken()).toString());
        }
        return Result.ok(vo);
    }

    // ==================== 需登录个人中心与账号安全接口 ====================

    /**
     * 查询当前登录用户资料（含邮箱/手机认证状态、是否已设密码、角色与 OAuth 绑定列表）。
     */
    @GetMapping("/profile")
    public Result<UserVO> getProfile() {
        return Result.ok(userService.getUser(UserContextUtils.requireUserId()));
    }

    /**
     * 修改当前登录用户资料（昵称、头像 URL）。
     */
    @PostMapping("/profile/update")
    public Result<UserVO> updateProfile(@RequestBody(required = false) UpdateUserRequest request) {
        return Result.ok(userService.updateUser(UserContextUtils.requireUserId(), request));
    }

    /**
     * 设置初始密码（无密码用户）或修改密码（有密码用户校验原密码）。
     */
    @PostMapping("/password/update")
    public Result<UserVO> updatePassword(@RequestBody(required = false) UpdatePasswordRequest request) {
        return Result.ok(userService.updatePassword(UserContextUtils.requireUserId(), request));
    }

    /**
     * 已登录态向新邮箱发送绑定验证码（{@code BIND_EMAIL}）。
     */
    @PostMapping("/email/bind-code")
    public Result<EmailCodeSendVO> sendBindEmailCode(
            @RequestBody(required = false) SendBindEmailCodeRequest request,
            HttpServletRequest httpRequest) {
        String clientIp = ClientIpUtils.extractClientIp(httpRequest);
        SendBindEmailCodeParam param = new SendBindEmailCodeParam(
                UserContextUtils.requireUserId(),
                request != null ? request.getEmail() : null,
                clientIp);
        return Result.ok(userService.sendBindEmailCode(param));
    }

    /**
     * 已登录态绑定或换绑邮箱。
     */
    @PostMapping("/email/bind")
    public Result<UserVO> bindEmail(@RequestBody(required = false) BindEmailRequest request) {
        return Result.ok(userService.bindEmail(UserContextUtils.requireUserId(), request));
    }

    /**
     * 已登录态获取绑定第三方账号的授权 URL。
     */
    @PostMapping("/oauth/{provider}/bind-url")
    public Result<OAuthAuthorizeVO> oauthBindUrl(@PathVariable String provider) {
        return Result.ok(oauthService.createBindAuthorizeUrl(UserContextUtils.requireUserId(), provider));
    }

    /**
     * 已登录态解绑第三方账号（逻辑删除 + 防锁死校验）。
     */
    @PostMapping("/oauth/{provider}/unbind")
    public Result<UserVO> oauthUnbind(@PathVariable String provider) {
        return Result.ok(oauthService.unbind(UserContextUtils.requireUserId(), provider));
    }

    // ==================== 用户长期记忆接口（保持不变） ====================

    /**
     * 查询当前登录用户的 User 级长期记忆（{@code MEMORY.md} 与按日归档记忆列表）。
     */
    @GetMapping("/memory")
    public Result<UserMemoryVO> getMemory() {
        return Result.ok(userMemoryService.getUserMemory(UserContextUtils.requireUserId()));
    }

    /**
     * 手动覆盖保存或清空当前登录用户的核心长期记忆（{@code MEMORY.md}）。
     */
    @PostMapping("/memory/update")
    public Result<UserMemoryVO> updateMemory(@RequestBody(required = false) UpdateUserMemoryRequest request) {
        return Result.ok(userMemoryService.updateUserMemory(UserContextUtils.requireUserId(), request));
    }

    /**
     * 删除当前登录用户的单条按日归档记忆文件（{@code memory/YYYY-MM-DD.md}）。
     */
    @PostMapping("/memory/daily/delete")
    public Result<UserMemoryVO> deleteDailyMemory(@RequestBody(required = false) DeleteDailyMemoryRequest request) {
        return Result.ok(userMemoryService.deleteDailyMemory(UserContextUtils.requireUserId(), request));
    }

    // ==================== 用户每日 Token 用量统计 ====================

    /**
     * 查询当前登录用户近 {@code days} 天的每日 Token 用量聚合（默认 14 天，限幅 1..90 天）。
     */
    @GetMapping("/usage/daily")
    public Result<UserDailyUsageVO> getDailyUsage(@RequestParam(required = false) Integer days) {
        return Result.ok(userUsageService.getDailyUsage(days));
    }

    /**
     * 更新当前登录用户的默认模型偏好（{@code platform} 或 {@code provider:{id}:{modelId}}）。
     */
    @PostMapping("/model-preference")
    public Result<UserVO> updateModelPreference(@RequestBody(required = false) UpdateModelPreferenceRequest request) {
        return Result.ok(userService.updateModelPreference(UserContextUtils.requireUserId(), request));
    }

    // ==================== 通用用户管理接口（受 AdminRoleInterceptor 守卫） ====================

    /**
     * 分页查询用户列表（支持关键词搜索、配额等级筛选与状态筛选）。
     */
    @GetMapping
    public Result<UserPageVO> listUsers(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Integer tier,
            @RequestParam(required = false) Short status,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return Result.ok(userService.listUsers(q, tier, status, page, size));
    }

    /**
     * 启用或禁用目标用户账号（安全防锁死，禁用后既有 JWT 即时失效）。
     */
    @PostMapping("/status")
    public Result<UserSummaryVO> updateUserStatus(@RequestBody(required = false) UpdateUserStatusRequest request) {
        return Result.ok(userService.updateUserStatus(UserContextUtils.requireUserId(), request));
    }
}
