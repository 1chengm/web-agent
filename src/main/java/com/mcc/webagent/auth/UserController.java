package com.mcc.webagent.auth;

import com.mcc.webagent.auth.dto.DeleteUserRequestDTO;
import com.mcc.webagent.auth.dto.UpdateUserRequestDTO;
import com.mcc.webagent.auth.vo.DeleteUserVO;
import com.mcc.webagent.auth.vo.UserVO;
import com.mcc.webagent.common.ApiException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户中心 REST 控制器：查询本人资料、修改本人账号字段、注销本人账号。
 * 头像上传复用通用文件接口 {@code POST /api/files/upload}，前端拿到完整 URL 后再调用本控制器更新。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@RestController
@RequestMapping("/api/users")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    /**
     * 查询当前登录用户的资料。
     *
     * @param user 当前登录用户
     * @return 用户视图对象
     */
    @GetMapping("/me")
    public ResponseEntity<UserVO> getUser(@AuthenticationPrincipal AuthenticatedUser user) {
        return ResponseEntity.ok(userService.getUser(requireUser(user)));
    }

    /**
     * 修改当前登录用户的账号字段（用户名、头像 URL）。
     *
     * @param user    当前登录用户
     * @param request 修改请求入参
     * @return 更新后的用户视图对象
     */
    @PutMapping("/me")
    public ResponseEntity<UserVO> updateUser(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestBody(required = false) UpdateUserRequestDTO request) {
        return ResponseEntity.ok(userService.updateUser(requireUser(user), request));
    }

    /**
     * 注销当前登录账号（二次校验密码）。
     *
     * @param user    当前登录用户
     * @param request 注销请求入参
     * @return 注销结果视图对象
     */
    @DeleteMapping("/me")
    public ResponseEntity<DeleteUserVO> deleteUser(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestBody(required = false) DeleteUserRequestDTO request) {
        AuthenticatedUser current = requireCurrent(user);
        return ResponseEntity.ok(userService.deleteUser(current.id(), current.jti(), request));
    }

    private static Long requireUser(AuthenticatedUser user) {
        return requireCurrent(user).id();
    }

    private static AuthenticatedUser requireCurrent(AuthenticatedUser user) {
        if (user == null) {
            throw ApiException.unauthorized("Unauthorized");
        }
        return user;
    }
}