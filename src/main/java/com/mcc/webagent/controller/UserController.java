package com.mcc.webagent.controller;

import com.mcc.webagent.common.result.Result;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.model.dto.UserAuthDTO;
import com.mcc.webagent.model.request.DeleteDailyMemoryRequest;
import com.mcc.webagent.model.request.DeleteUserRequest;
import com.mcc.webagent.model.request.UpdateUserMemoryRequest;
import com.mcc.webagent.model.request.UpdateUserRequest;
import com.mcc.webagent.model.vo.AuthVO;
import com.mcc.webagent.model.vo.DeleteUserVO;
import com.mcc.webagent.model.vo.UserMemoryVO;
import com.mcc.webagent.model.vo.UserVO;
import com.mcc.webagent.service.UserMemoryService;
import com.mcc.webagent.service.UserService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 统一用户与认证 REST 控制器：提供注册、登录、无状态登出、个人资料查询/修改与账号注销接口。
 * 全接口严格遵循 GET/POST 约定。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;
    private final UserMemoryService userMemoryService;
    private final JwtUtils jwtUtils;

    /**
     * 注册新账号并签发无状态 JWT 令牌及认证 Cookie。
     */
    @PostMapping("/register")
    public Result<AuthVO> register(
            @RequestBody(required = false) UserAuthDTO request,
            HttpServletResponse response) {
        AuthVO auth = userService.register(request);
        response.addHeader(HttpHeaders.SET_COOKIE, jwtUtils.buildAuthCookie(auth.getToken()).toString());
        return Result.ok(auth);
    }

    /**
     * 账号登录并下发无状态 JWT 令牌及 HttpOnly 认证 Cookie。
     */
    @PostMapping("/login")
    public Result<AuthVO> login(
            @RequestBody(required = false) UserAuthDTO request,
            HttpServletResponse response) {
        AuthVO auth = userService.login(request);
        response.addHeader(HttpHeaders.SET_COOKIE, jwtUtils.buildAuthCookie(auth.getToken()).toString());
        return Result.ok(auth);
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

    /**
     * 查询当前登录用户资料。
     */
    @GetMapping("/profile")
    public Result<UserVO> getProfile() {
        return Result.ok(userService.getUser(UserContextUtils.requireUserId()));
    }

    /**
     * 修改当前登录用户资料（用户名、头像 URL）。
     */
    @PostMapping("/profile/update")
    public Result<UserVO> updateProfile(@RequestBody(required = false) UpdateUserRequest request) {
        return Result.ok(userService.updateUser(UserContextUtils.requireUserId(), request));
    }

    /**
     * 注销当前登录账号（二次校验密码）并清除浏览器认证 Cookie。
     */
    @PostMapping("/delete")
    public Result<DeleteUserVO> deleteUser(
            @RequestBody(required = false) DeleteUserRequest request,
            HttpServletResponse response) {
        DeleteUserVO vo = userService.deleteUser(UserContextUtils.requireUserId(), request);
        response.addHeader(HttpHeaders.SET_COOKIE, jwtUtils.buildClearCookie().toString());
        return Result.ok(vo);
    }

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
}
