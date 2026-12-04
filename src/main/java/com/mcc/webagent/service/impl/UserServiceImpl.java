package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.MailPurposeEnum;
import com.mcc.webagent.common.enums.UserStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.common.util.PasswordHashUtils;
import com.mcc.webagent.common.util.UserValidationUtils;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.model.dto.UserCreateDTO;
import com.mcc.webagent.model.dto.UserUpdateDTO;
import com.mcc.webagent.model.param.EmailCodeSendParam;
import com.mcc.webagent.model.param.EmailCodeVerifyParam;
import com.mcc.webagent.model.param.SendBindEmailCodeParam;
import com.mcc.webagent.model.po.UserPO;
import com.mcc.webagent.model.request.BindEmailRequest;
import com.mcc.webagent.model.request.EmailCodeLoginRequest;
import com.mcc.webagent.model.request.EmailRegisterRequest;
import com.mcc.webagent.model.request.PasswordLoginRequest;
import com.mcc.webagent.model.request.ResetPasswordRequest;
import com.mcc.webagent.model.request.SendEmailCodeRequest;
import com.mcc.webagent.model.request.UpdatePasswordRequest;
import com.mcc.webagent.model.request.UpdateUserRequest;
import com.mcc.webagent.model.vo.AuthVO;
import com.mcc.webagent.model.vo.EmailCodeSendVO;
import com.mcc.webagent.model.vo.UserVO;
import com.mcc.webagent.service.EmailVerificationService;
import com.mcc.webagent.service.FileStorageService;
import com.mcc.webagent.service.UserService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.Objects;

/**
 * 统一用户认证与账号管理业务服务实现：
 * 专注业务规则编排，所有数据持久化统一通过 {@link UserAccountManager} 标准原子 CRUD 完成。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private static final Logger logger = LoggerFactory.getLogger(UserServiceImpl.class);

    private final UserAccountManager userAccountManager;
    private final EmailVerificationService emailVerificationService;
    private final JwtUtils jwtUtils;
    private final FileStorageService fileStorageService;

    @Override
    public EmailCodeSendVO sendPublicEmailCode(SendEmailCodeRequest request, String clientIp) {
        if (request == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        MailPurposeEnum purpose = MailPurposeEnum.fromCode(request.getPurpose());
        if (purpose == null || !purpose.isPublicAllowed()) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "不支持的验证码发送场景");
        }
        String email = UserValidationUtils.normalizeAndValidateEmail(request.getEmail());
        UserPO existing = userAccountManager.findUserByEmail(email);

        if (purpose == MailPurposeEnum.REGISTER) {
            if (existing != null) {
                throw BusinessException.of(ErrorCodeEnum.EMAIL_EXISTS);
            }
        } else {
            if (existing == null) {
                throw BusinessException.of(ErrorCodeEnum.USER_NOT_FOUND, "该邮箱尚未注册");
            }
            if (!UserStatusEnum.NORMAL.matches(existing.getStatus())) {
                throw BusinessException.of(ErrorCodeEnum.USER_DISABLED);
            }
        }
        return emailVerificationService.sendCode(new EmailCodeSendParam(purpose, email, clientIp));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AuthVO register(EmailRegisterRequest request) {
        if (request == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        String email = UserValidationUtils.normalizeAndValidateEmail(request.getEmail());
        UserValidationUtils.validatePassword(request.getPassword());
        String nickname = UserValidationUtils.resolveEmailRegisterNickname(request.getNickname(), email);

        if (userAccountManager.findUserByEmail(email) != null) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_EXISTS);
        }
        emailVerificationService.verifyAndConsume(
                new EmailCodeVerifyParam(MailPurposeEnum.REGISTER, email, request.getCode()));

        UserCreateDTO createDTO = UserCreateDTO.builder()
                .email(email)
                .emailVerified(Boolean.TRUE)
                .phoneVerified(Boolean.FALSE)
                .passwordHash(PasswordHashUtils.hash(request.getPassword()))
                .nickname(nickname)
                .build();
        UserPO user;
        try {
            user = userAccountManager.insertUser(createDTO);
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_EXISTS);
        }

        return new AuthVO(jwtUtils.generateToken(user.getId()), userAccountManager.getUserVO(user));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AuthVO login(PasswordLoginRequest request) {
        if (request == null || !StringUtils.hasText(request.getAccount())
                || request.getPassword() == null || request.getPassword().isEmpty()) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_CREDENTIALS);
        }
        String account = request.getAccount().trim().toLowerCase(Locale.ROOT);
        UserPO user = userAccountManager.findUserByEmail(account);
        if (user == null) {
            throw BusinessException.unauthorized("邮箱或密码错误");
        }
        if (!UserStatusEnum.NORMAL.matches(user.getStatus())) {
            throw BusinessException.of(ErrorCodeEnum.USER_DISABLED);
        }
        if (user.getPasswordHash() == null || !PasswordHashUtils.verify(request.getPassword(), user.getPasswordHash())) {
            throw BusinessException.unauthorized("邮箱或密码错误");
        }

        userAccountManager.updateUser(UserUpdateDTO.builder()
                .id(user.getId())
                .lastLoginAt(OffsetDateTime.now())
                .build());

        return new AuthVO(jwtUtils.generateToken(user.getId()), userAccountManager.getUserVO(user));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AuthVO loginByEmailCode(EmailCodeLoginRequest request) {
        if (request == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        String email = UserValidationUtils.normalizeAndValidateEmail(request.getEmail());
        UserPO user = userAccountManager.findUserByEmail(email);
        if (user == null) {
            throw BusinessException.of(ErrorCodeEnum.USER_NOT_FOUND, "该邮箱尚未注册");
        }
        if (!UserStatusEnum.NORMAL.matches(user.getStatus())) {
            throw BusinessException.of(ErrorCodeEnum.USER_DISABLED);
        }

        emailVerificationService.verifyAndConsume(
                new EmailCodeVerifyParam(MailPurposeEnum.LOGIN, email, request.getCode()));

        UserUpdateDTO.UserUpdateDTOBuilder updateBuilder = UserUpdateDTO.builder()
                .id(user.getId())
                .lastLoginAt(OffsetDateTime.now());
        if (!Boolean.TRUE.equals(user.getEmailVerified())) {
            updateBuilder.emailVerified(Boolean.TRUE);
            user.setEmailVerified(Boolean.TRUE);
        }
        userAccountManager.updateUser(updateBuilder.build());

        return new AuthVO(jwtUtils.generateToken(user.getId()), userAccountManager.getUserVO(user));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void resetPassword(ResetPasswordRequest request) {
        if (request == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        String email = UserValidationUtils.normalizeAndValidateEmail(request.getEmail());
        UserValidationUtils.validatePassword(request.getNewPassword());

        UserPO user = userAccountManager.findUserByEmail(email);
        if (user == null) {
            throw BusinessException.of(ErrorCodeEnum.USER_NOT_FOUND, "该邮箱尚未注册");
        }
        if (!UserStatusEnum.NORMAL.matches(user.getStatus())) {
            throw BusinessException.of(ErrorCodeEnum.USER_DISABLED);
        }

        emailVerificationService.verifyAndConsume(
                new EmailCodeVerifyParam(MailPurposeEnum.RESET_PASSWORD, email, request.getCode()));

        userAccountManager.updateUser(UserUpdateDTO.builder()
                .id(user.getId())
                .passwordHash(PasswordHashUtils.hash(request.getNewPassword()))
                .emailVerified(Boolean.TRUE)
                .build());
    }

    @Override
    public void logout() {
        logger.debug("处理无状态用户登出请求");
    }

    @Override
    public UserVO getUser(Long userId) {
        return userAccountManager.getUserVO(userAccountManager.findActiveUserById(userId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserVO updateUser(Long userId, UpdateUserRequest request) {
        if (request == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        UserPO user = userAccountManager.findActiveUserById(userId);
        boolean changed = false;
        String replacedAvatarUrl = null;
        UserUpdateDTO.UserUpdateDTOBuilder updateBuilder = UserUpdateDTO.builder().id(userId);

        if (request.getNickname() != null) {
            String nickname = request.getNickname().trim();
            if (nickname.isEmpty() || nickname.length() > ChatConstant.MAX_NICKNAME_LENGTH) {
                throw BusinessException.of(ErrorCodeEnum.INVALID_NICKNAME);
            }
            if (!nickname.equals(user.getNickname())) {
                updateBuilder.nickname(nickname);
                user.setNickname(nickname);
                changed = true;
            }
        }

        if (request.getAvatarUrl() != null) {
            String rawAvatar = request.getAvatarUrl().trim();
            if (rawAvatar.length() > ChatConstant.MAX_AVATAR_URL_LENGTH) {
                throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "头像地址过长");
            }
            String nextAvatar = rawAvatar.isEmpty() ? null : rawAvatar;
            if (!Objects.equals(nextAvatar, user.getAvatarUrl())) {
                replacedAvatarUrl = user.getAvatarUrl();
                if (nextAvatar == null) {
                    updateBuilder.clearAvatar(true);
                } else {
                    updateBuilder.avatarUrl(nextAvatar);
                }
                user.setAvatarUrl(nextAvatar);
                changed = true;
            }
        }

        if (changed) {
            userAccountManager.updateUser(updateBuilder.build());
            if (StringUtils.hasText(replacedAvatarUrl) && fileStorageService != null) {
                fileStorageService.deleteByUrl(replacedAvatarUrl);
            }
        }
        return userAccountManager.getUserVO(user);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserVO updatePassword(Long userId, UpdatePasswordRequest request) {
        if (request == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        UserPO user = userAccountManager.findActiveUserById(userId);
        UserValidationUtils.validatePassword(request.getNewPassword());

        if (StringUtils.hasText(user.getPasswordHash())) {
            if (!StringUtils.hasText(request.getOldPassword())
                    || !PasswordHashUtils.verify(request.getOldPassword(), user.getPasswordHash())) {
                throw BusinessException.of(ErrorCodeEnum.INVALID_PASSWORD, "原密码不正确");
            }
        }

        String nextHash = PasswordHashUtils.hash(request.getNewPassword());
        userAccountManager.updateUser(UserUpdateDTO.builder()
                .id(userId)
                .passwordHash(nextHash)
                .build());
        user.setPasswordHash(nextHash);

        return userAccountManager.getUserVO(user);
    }

    @Override
    public EmailCodeSendVO sendBindEmailCode(SendBindEmailCodeParam param) {
        if (param == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        UserPO user = userAccountManager.findActiveUserById(param.getUserId());
        String email = UserValidationUtils.normalizeAndValidateEmail(param.getEmail());
        if (email.equals(user.getEmail()) && Boolean.TRUE.equals(user.getEmailVerified())) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "当前账号已绑定该邮箱");
        }
        UserPO occupant = userAccountManager.findUserByEmail(email);
        if (occupant != null && !param.getUserId().equals(occupant.getId())) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_EXISTS, "该邮箱已被其他账号使用");
        }
        return emailVerificationService.sendCode(
                new EmailCodeSendParam(MailPurposeEnum.BIND_EMAIL, email, param.getClientIp()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserVO bindEmail(Long userId, BindEmailRequest request) {
        UserPO user = userAccountManager.findActiveUserById(userId);
        if (request == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        String email = UserValidationUtils.normalizeAndValidateEmail(request.getEmail());
        UserPO occupant = userAccountManager.findUserByEmail(email);
        if (occupant != null && !userId.equals(occupant.getId())) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_EXISTS, "该邮箱已被其他账号使用");
        }

        emailVerificationService.verifyAndConsume(
                new EmailCodeVerifyParam(MailPurposeEnum.BIND_EMAIL, email, request.getCode()));

        try {
            userAccountManager.updateUser(UserUpdateDTO.builder()
                    .id(userId)
                    .email(email)
                    .emailVerified(Boolean.TRUE)
                    .build());
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_EXISTS, "该邮箱已被其他账号使用");
        }

        user.setEmail(email);
        user.setEmailVerified(Boolean.TRUE);
        return userAccountManager.getUserVO(user);
    }
}
