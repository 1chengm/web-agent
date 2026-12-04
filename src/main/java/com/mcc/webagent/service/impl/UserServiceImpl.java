package com.mcc.webagent.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.MailPurposeEnum;
import com.mcc.webagent.common.enums.UserStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.common.util.PasswordHashUtils;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.mapper.UserMapper;
import com.mcc.webagent.model.po.UserPO;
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
import com.mcc.webagent.service.EmailVerificationService;
import com.mcc.webagent.service.FileStorageService;
import com.mcc.webagent.service.UserService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.Objects;

/**
 * 统一用户认证与账号管理业务服务实现：
 * 覆盖邮箱验证码注册、账号密码登录、邮箱免密登录、忘记密码重置、个人资料修改、
 * 初始/修改密码、绑定与换绑邮箱等全流程；密码统一采用加盐 PBKDF2-HMAC-SHA256 哈希。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private static final Logger logger = LoggerFactory.getLogger(UserServiceImpl.class);

    private final UserMapper userMapper;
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
        String email = userAccountManager.normalizeAndValidateEmail(request.getEmail());
        UserPO existing = userAccountManager.findByEmail(email);

        if (purpose == MailPurposeEnum.REGISTER) {
            if (existing != null) {
                throw BusinessException.of(ErrorCodeEnum.EMAIL_EXISTS);
            }
        } else {
            // LOGIN / RESET_PASSWORD 遇到未注册邮箱严格返回 404
            if (existing == null) {
                throw BusinessException.of(ErrorCodeEnum.USER_NOT_FOUND, "该邮箱尚未注册");
            }
            if (!UserStatusEnum.NORMAL.matches(existing.getStatus())) {
                throw BusinessException.of(ErrorCodeEnum.USER_DISABLED);
            }
        }
        return emailVerificationService.sendCode(purpose, email, clientIp);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AuthVO register(EmailRegisterRequest request) {
        if (request == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        String email = userAccountManager.normalizeAndValidateEmail(request.getEmail());
        userAccountManager.validatePassword(request.getPassword());
        String nickname = userAccountManager.resolveEmailRegisterNickname(request.getNickname(), email);

        if (userAccountManager.findByEmail(email) != null) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_EXISTS);
        }

        emailVerificationService.verifyAndConsume(MailPurposeEnum.REGISTER, email, request.getCode());

        OffsetDateTime now = OffsetDateTime.now();
        UserPO user = new UserPO();
        user.setEmail(email);
        user.setEmailVerified(Boolean.TRUE);
        user.setPhone(null);
        user.setPhoneVerified(Boolean.FALSE);
        user.setPasswordHash(PasswordHashUtils.hash(request.getPassword()));
        user.setNickname(nickname);
        user.setAvatarUrl(null);
        user.setStatus(UserStatusEnum.NORMAL.getCode());
        user.setDeleteFlag(ChatConstant.DELETE_FLAG_ACTIVE);
        user.setLastLoginAt(now);
        user.setCreatedAt(now);
        user.setUpdatedAt(now);

        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_EXISTS);
        }

        userAccountManager.assignDefaultUserRole(user.getId());
        String token = jwtUtils.generateToken(user.getId());
        return new AuthVO(token, userAccountManager.buildUserVO(user));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AuthVO login(PasswordLoginRequest request) {
        if (request == null || isBlank(request.getAccount()) || request.getPassword() == null || request.getPassword().isEmpty()) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_CREDENTIALS);
        }
        String account = request.getAccount().trim().toLowerCase(Locale.ROOT);
        UserPO user = userAccountManager.findByEmail(account);
        if (user == null) {
            throw BusinessException.unauthorized("邮箱或密码错误");
        }
        if (!UserStatusEnum.NORMAL.matches(user.getStatus())) {
            throw BusinessException.of(ErrorCodeEnum.USER_DISABLED);
        }
        if (user.getPasswordHash() == null || !PasswordHashUtils.verify(request.getPassword(), user.getPasswordHash())) {
            throw BusinessException.unauthorized("邮箱或密码错误");
        }

        OffsetDateTime now = OffsetDateTime.now();
        userAccountManager.touchLastLoginAt(user.getId(), now);
        user.setLastLoginAt(now);

        String token = jwtUtils.generateToken(user.getId());
        return new AuthVO(token, userAccountManager.buildUserVO(user));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AuthVO loginByEmailCode(EmailCodeLoginRequest request) {
        if (request == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        String email = userAccountManager.normalizeAndValidateEmail(request.getEmail());
        UserPO user = userAccountManager.findByEmail(email);
        if (user == null) {
            throw BusinessException.of(ErrorCodeEnum.USER_NOT_FOUND, "该邮箱尚未注册");
        }
        if (!UserStatusEnum.NORMAL.matches(user.getStatus())) {
            throw BusinessException.of(ErrorCodeEnum.USER_DISABLED);
        }

        emailVerificationService.verifyAndConsume(MailPurposeEnum.LOGIN, email, request.getCode());

        OffsetDateTime now = OffsetDateTime.now();
        LambdaUpdateWrapper<UserPO> wrapper = new LambdaUpdateWrapper<UserPO>()
                .eq(UserPO::getId, user.getId())
                .set(UserPO::getLastLoginAt, now)
                .set(UserPO::getUpdatedAt, now);
        if (!Boolean.TRUE.equals(user.getEmailVerified())) {
            wrapper.set(UserPO::getEmailVerified, Boolean.TRUE);
            user.setEmailVerified(Boolean.TRUE);
        }
        userMapper.update(null, wrapper);
        user.setLastLoginAt(now);

        String token = jwtUtils.generateToken(user.getId());
        return new AuthVO(token, userAccountManager.buildUserVO(user));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void resetPassword(ResetPasswordRequest request) {
        if (request == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        String email = userAccountManager.normalizeAndValidateEmail(request.getEmail());
        userAccountManager.validatePassword(request.getNewPassword());

        UserPO user = userAccountManager.findByEmail(email);
        if (user == null) {
            throw BusinessException.of(ErrorCodeEnum.USER_NOT_FOUND, "该邮箱尚未注册");
        }
        if (!UserStatusEnum.NORMAL.matches(user.getStatus())) {
            throw BusinessException.of(ErrorCodeEnum.USER_DISABLED);
        }

        emailVerificationService.verifyAndConsume(MailPurposeEnum.RESET_PASSWORD, email, request.getCode());

        OffsetDateTime now = OffsetDateTime.now();
        String newHash = PasswordHashUtils.hash(request.getNewPassword());
        userMapper.update(null, new LambdaUpdateWrapper<UserPO>()
                .eq(UserPO::getId, user.getId())
                .set(UserPO::getPasswordHash, newHash)
                .set(UserPO::getEmailVerified, Boolean.TRUE)
                .set(UserPO::getUpdatedAt, now));
    }

    @Override
    public void logout() {
        logger.debug("处理无状态用户登出请求");
    }

    @Override
    public UserVO getUser(Long userId) {
        return userAccountManager.buildUserVO(requireActiveUser(userId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserVO updateUser(Long userId, UpdateUserRequest request) {
        if (request == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        UserPO user = requireActiveUser(userId);
        boolean changed = false;
        String replacedAvatarUrl = null;
        LambdaUpdateWrapper<UserPO> wrapper = new LambdaUpdateWrapper<UserPO>()
                .eq(UserPO::getId, userId);

        if (request.getNickname() != null) {
            String nickname = request.getNickname().trim();
            if (nickname.isEmpty() || nickname.length() > ChatConstant.MAX_NICKNAME_LENGTH) {
                throw BusinessException.of(ErrorCodeEnum.INVALID_NICKNAME);
            }
            if (!nickname.equals(user.getNickname())) {
                wrapper.set(UserPO::getNickname, nickname);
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
                wrapper.set(UserPO::getAvatarUrl, nextAvatar);
                user.setAvatarUrl(nextAvatar);
                changed = true;
            }
        }

        if (changed) {
            OffsetDateTime now = OffsetDateTime.now();
            wrapper.set(UserPO::getUpdatedAt, now);
            userMapper.update(null, wrapper);
            user.setUpdatedAt(now);
            if (replacedAvatarUrl != null && !replacedAvatarUrl.isBlank() && fileStorageService != null) {
                fileStorageService.deleteByUrl(replacedAvatarUrl);
            }
        }
        return userAccountManager.buildUserVO(user);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserVO updatePassword(Long userId, UpdatePasswordRequest request) {
        if (request == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        UserPO user = requireActiveUser(userId);
        userAccountManager.validatePassword(request.getNewPassword());

        boolean hasExistingPassword = user.getPasswordHash() != null && !user.getPasswordHash().isBlank();
        if (hasExistingPassword) {
            if (isBlank(request.getOldPassword())
                    || !PasswordHashUtils.verify(request.getOldPassword(), user.getPasswordHash())) {
                throw BusinessException.of(ErrorCodeEnum.INVALID_PASSWORD, "原密码不正确");
            }
        }

        String nextHash = PasswordHashUtils.hash(request.getNewPassword());
        OffsetDateTime now = OffsetDateTime.now();
        userMapper.update(null, new LambdaUpdateWrapper<UserPO>()
                .eq(UserPO::getId, userId)
                .set(UserPO::getPasswordHash, nextHash)
                .set(UserPO::getUpdatedAt, now));
        user.setPasswordHash(nextHash);
        user.setUpdatedAt(now);

        return userAccountManager.buildUserVO(user);
    }

    @Override
    public EmailCodeSendVO sendBindEmailCode(Long userId, SendBindEmailCodeRequest request, String clientIp) {
        UserPO user = requireActiveUser(userId);
        if (request == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        String email = userAccountManager.normalizeAndValidateEmail(request.getEmail());
        if (email.equals(user.getEmail()) && Boolean.TRUE.equals(user.getEmailVerified())) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "当前账号已绑定该邮箱");
        }
        UserPO occupant = userAccountManager.findByEmail(email);
        if (occupant != null && !userId.equals(occupant.getId())) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_EXISTS, "该邮箱已被其他账号使用");
        }
        return emailVerificationService.sendCode(MailPurposeEnum.BIND_EMAIL, email, clientIp);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserVO bindEmail(Long userId, BindEmailRequest request) {
        UserPO user = requireActiveUser(userId);
        if (request == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        String email = userAccountManager.normalizeAndValidateEmail(request.getEmail());
        UserPO occupant = userAccountManager.findByEmail(email);
        if (occupant != null && !userId.equals(occupant.getId())) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_EXISTS, "该邮箱已被其他账号使用");
        }

        emailVerificationService.verifyAndConsume(MailPurposeEnum.BIND_EMAIL, email, request.getCode());

        OffsetDateTime now = OffsetDateTime.now();
        try {
            userMapper.update(null, new LambdaUpdateWrapper<UserPO>()
                    .eq(UserPO::getId, userId)
                    .set(UserPO::getEmail, email)
                    .set(UserPO::getEmailVerified, Boolean.TRUE)
                    .set(UserPO::getUpdatedAt, now));
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(ErrorCodeEnum.EMAIL_EXISTS, "该邮箱已被其他账号使用");
        }

        user.setEmail(email);
        user.setEmailVerified(Boolean.TRUE);
        user.setUpdatedAt(now);
        return userAccountManager.buildUserVO(user);
    }

    /**
     * 校验用户存在且状态为正常（{@code status == NORMAL}）。
     */
    UserPO requireActiveUser(Long userId) {
        return userAccountManager.requireActiveUser(userId);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
