package com.mcc.webagent.service;

import com.mcc.webagent.model.param.SendBindEmailCodeParam;
import com.mcc.webagent.model.request.BindEmailRequest;
import com.mcc.webagent.model.request.EmailCodeLoginRequest;
import com.mcc.webagent.model.request.EmailRegisterRequest;
import com.mcc.webagent.model.request.PasswordLoginRequest;
import com.mcc.webagent.model.request.ResetPasswordRequest;
import com.mcc.webagent.model.request.SendEmailCodeRequest;
import com.mcc.webagent.model.request.UpdateModelPreferenceRequest;
import com.mcc.webagent.model.request.UpdatePasswordRequest;
import com.mcc.webagent.model.request.UpdateUserRequest;
import com.mcc.webagent.model.request.UpdateUserStatusRequest;
import com.mcc.webagent.model.vo.AuthVO;
import com.mcc.webagent.model.vo.EmailCodeSendVO;
import com.mcc.webagent.model.vo.UserPageVO;
import com.mcc.webagent.model.vo.UserSummaryVO;
import com.mcc.webagent.model.vo.UserVO;

/**
 * 统一用户认证与账号管理业务服务接口。
 *
 * @author web-agent
 * @since 2026-12-04
 */
public interface UserService {

    EmailCodeSendVO sendPublicEmailCode(SendEmailCodeRequest request, String clientIp);

    AuthVO register(EmailRegisterRequest request);

    AuthVO login(PasswordLoginRequest request);

    AuthVO loginByEmailCode(EmailCodeLoginRequest request);

    void resetPassword(ResetPasswordRequest request);

    void logout();

    UserVO getUser(Long userId);

    UserVO updateUser(Long userId, UpdateUserRequest request);

    UserVO updatePassword(Long userId, UpdatePasswordRequest request);

    EmailCodeSendVO sendBindEmailCode(SendBindEmailCodeParam param);

    UserVO bindEmail(Long userId, BindEmailRequest request);

    /**
     * 更新当前登录用户的默认模型偏好（{@code platform} 或 {@code provider:{id}:{modelId}}）。
     */
    UserVO updateModelPreference(Long userId, UpdateModelPreferenceRequest request);

    /**
     * 通用用户管理分页查询（搜索关键词、配额等级与账号状态筛选，受 {@code AdminRoleInterceptor} 守卫）。
     */
    UserPageVO listUsers(String keyword, Integer quotaTier, Short status, Integer page, Integer size);

    /**
     * 启用或禁用目标用户账号（禁止禁用自己或最后一个活跃管理员，受 {@code AdminRoleInterceptor} 守卫）。
     */
    UserSummaryVO updateUserStatus(Long operatorUserId, UpdateUserStatusRequest request);
}
