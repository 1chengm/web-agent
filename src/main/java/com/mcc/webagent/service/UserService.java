package com.mcc.webagent.service;

import com.mcc.webagent.model.request.BindEmailRequest;
import com.mcc.webagent.model.request.EmailCodeLoginRequest;
import com.mcc.webagent.model.request.EmailRegisterRequest;
import com.mcc.webagent.model.request.PasswordLoginRequest;
import com.mcc.webagent.model.request.ResetPasswordRequest;
import com.mcc.webagent.model.request.SendBindEmailCodeRequest;
import com.mcc.webagent.model.request.SendEmailCodeRequest;
import com.mcc.webagent.model.request.UpdatePasswordRequest;
import com.mcc.webagent.model.request.UpdateUserRequest;
import com.mcc.webagent.model.vo.AuthVO;
import com.mcc.webagent.model.vo.EmailCodeSendVO;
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

    EmailCodeSendVO sendBindEmailCode(Long userId, SendBindEmailCodeRequest request, String clientIp);

    UserVO bindEmail(Long userId, BindEmailRequest request);
}
