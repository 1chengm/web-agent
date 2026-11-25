package com.mcc.webagent.auth;

import com.mcc.webagent.auth.dto.DeleteUserRequestDTO;
import com.mcc.webagent.auth.dto.UpdateUserRequestDTO;
import com.mcc.webagent.auth.vo.DeleteUserVO;
import com.mcc.webagent.auth.vo.UserVO;

/**
 * 用户业务服务接口：查询本人资料、修改本人账号字段、注销本人账号。
 * 头像 URL 由通用文件上传接口（{@code POST /api/files/upload}）返回后传入本服务持久化。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public interface UserService {

    /**
     * 查询本人资料。
     *
     * @param userId 用户主键 ID
     * @return 用户视图对象
     */
    UserVO getUser(Long userId);

    /**
     * 修改本人账号字段（用户名、头像 URL）。
     *
     * @param userId  用户主键 ID
     * @param request 修改请求入参
     * @return 更新后的用户视图对象
     */
    UserVO updateUser(Long userId, UpdateUserRequestDTO request);

    /**
     * 注销本人账号：二次校验密码、禁用账号并吊销当前会话。
     *
     * @param userId  用户主键 ID
     * @param jti     当前会话 JWT 唯一标识
     * @param request 注销请求入参
     * @return 注销结果视图对象
     */
    DeleteUserVO deleteUser(Long userId, String jti, DeleteUserRequestDTO request);
}