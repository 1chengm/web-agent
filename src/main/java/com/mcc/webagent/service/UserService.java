package com.mcc.webagent.service;

import com.mcc.webagent.model.dto.UserAuthDTO;
import com.mcc.webagent.model.request.DeleteUserRequest;
import com.mcc.webagent.model.request.UpdateUserRequest;
import com.mcc.webagent.model.vo.AuthVO;
import com.mcc.webagent.model.vo.DeleteUserVO;
import com.mcc.webagent.model.vo.UserVO;

/**
 * 统一用户生命周期业务服务接口：注册、登录、登出、资料查询、资料修改与账号注销。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public interface UserService {

    AuthVO register(UserAuthDTO dto);

    AuthVO login(UserAuthDTO dto);

    void logout();

    UserVO getUser(Long userId);

    UserVO updateUser(Long userId, UpdateUserRequest request);

    DeleteUserVO deleteUser(Long userId, DeleteUserRequest request);
}
