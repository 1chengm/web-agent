package com.mcc.webagent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.UserStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.mapper.SysUserMapper;
import com.mcc.webagent.model.dto.UserAuthDTO;
import com.mcc.webagent.model.po.SysUserPO;
import com.mcc.webagent.model.request.DeleteUserRequest;
import com.mcc.webagent.model.request.UpdateUserRequest;
import com.mcc.webagent.model.vo.AuthVO;
import com.mcc.webagent.model.vo.DeleteUserVO;
import com.mcc.webagent.model.vo.UserVO;
import com.mcc.webagent.service.FileStorageService;
import com.mcc.webagent.service.UserService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;

/**
 * 统一用户全生命周期业务服务实现：注册、登录、无状态登出、资料查询/修改与账号逻辑注销。
 * 密码统一使用 MD5 摘要存储，校验采用 {@link MessageDigest#isEqual(byte[], byte[])} 常数时间比对。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private static final Logger logger = LoggerFactory.getLogger(UserServiceImpl.class);

    private final SysUserMapper sysUserMapper;
    private final JwtUtils jwtUtils;
    private final FileStorageService fileStorageService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AuthVO register(UserAuthDTO dto) {
        if (dto == null || dto.getUsername() == null || dto.getPassword() == null) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_CREDENTIALS);
        }
        String username = dto.getUsername().trim();
        String password = dto.getPassword();
        if (username.isEmpty() || username.length() > ChatConstant.MAX_USERNAME_LENGTH) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_USERNAME);
        }
        if (password.isBlank() || password.length() > ChatConstant.MAX_PASSWORD_LENGTH) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PASSWORD);
        }

        SysUserPO existing = sysUserMapper.selectOne(
                new LambdaQueryWrapper<SysUserPO>()
                        .select(SysUserPO::getId)
                        .eq(SysUserPO::getUsername, username));
        if (existing != null) {
            throw BusinessException.of(ErrorCodeEnum.USERNAME_EXISTS);
        }

        OffsetDateTime now = OffsetDateTime.now();
        SysUserPO userPO = new SysUserPO();
        userPO.setUsername(username);
        userPO.setPasswordHash(md5Hex(password));
        userPO.setStatus(UserStatusEnum.NORMAL.getCode());
        userPO.setCreatedAt(now);
        userPO.setUpdatedAt(now);

        try {
            sysUserMapper.insert(userPO);
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(ErrorCodeEnum.USERNAME_EXISTS);
        }

        String token = jwtUtils.generateToken(userPO.getId(), userPO.getUsername());
        return new AuthVO(token, BeanCopyUtils.copy(userPO, UserVO::new));
    }

    @Override
    public AuthVO login(UserAuthDTO dto) {
        if (dto == null || dto.getUsername() == null || dto.getPassword() == null) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_CREDENTIALS);
        }
        String username = dto.getUsername().trim();
        String password = dto.getPassword();
        if (username.isEmpty() || password.isEmpty()) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_CREDENTIALS);
        }

        SysUserPO userPO = sysUserMapper.selectOne(
                new LambdaQueryWrapper<SysUserPO>()
                        .select(SysUserPO::getId, SysUserPO::getUsername, SysUserPO::getPasswordHash,
                                SysUserPO::getAvatarUrl, SysUserPO::getStatus)
                        .eq(SysUserPO::getUsername, username));
        if (userPO == null || !UserStatusEnum.NORMAL.matches(userPO.getStatus())) {
            throw BusinessException.unauthorized("Invalid username or password");
        }
        if (!matchesPassword(password, userPO.getPasswordHash())) {
            throw BusinessException.unauthorized("Invalid username or password");
        }

        String token = jwtUtils.generateToken(userPO.getId(), userPO.getUsername());
        return new AuthVO(token, BeanCopyUtils.copy(userPO, UserVO::new));
    }

    @Override
    public void logout() {
        logger.debug("处理无状态用户登出请求");
    }

    @Override
    public UserVO getUser(Long userId) {
        return BeanCopyUtils.copy(requireUser(userId), UserVO::new);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserVO updateUser(Long userId, UpdateUserRequest request) {
        if (request == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        SysUserPO userPO = requireUser(userId);
        boolean changed = false;
        String replacedAvatarUrl = null;

        if (request.getUsername() != null) {
            String username = request.getUsername().trim();
            if (username.isEmpty() || username.length() > ChatConstant.MAX_USERNAME_LENGTH) {
                throw BusinessException.of(ErrorCodeEnum.INVALID_USERNAME);
            }
            if (!username.equals(userPO.getUsername())) {
                ensureUsernameAvailable(username, userId);
                userPO.setUsername(username);
                changed = true;
            }
        }

        if (request.getAvatarUrl() != null) {
            String avatarUrl = request.getAvatarUrl().trim();
            if (avatarUrl.length() > ChatConstant.MAX_AVATAR_URL_LENGTH) {
                throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "头像地址过长");
            }
            if (!avatarUrl.equals(userPO.getAvatarUrl())) {
                replacedAvatarUrl = userPO.getAvatarUrl();
                userPO.setAvatarUrl(avatarUrl.isEmpty() ? null : avatarUrl);
                changed = true;
            }
        }

        if (changed) {
            userPO.setUpdatedAt(OffsetDateTime.now());
            try {
                sysUserMapper.updateById(userPO);
            } catch (DuplicateKeyException e) {
                throw BusinessException.of(ErrorCodeEnum.USERNAME_EXISTS);
            }
            if (replacedAvatarUrl != null && !replacedAvatarUrl.isBlank() && fileStorageService != null) {
                fileStorageService.deleteByUrl(replacedAvatarUrl);
            }
        }
        return BeanCopyUtils.copy(requireUser(userId), UserVO::new);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DeleteUserVO deleteUser(Long userId, DeleteUserRequest request) {
        if (request == null || request.getPassword() == null || request.getPassword().isEmpty()) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_CREDENTIALS);
        }
        SysUserPO userPO = requireUser(userId);
        if (!matchesPassword(request.getPassword(), userPO.getPasswordHash())) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PASSWORD, "密码不正确");
        }

        userPO.setStatus(UserStatusEnum.DISABLED.getCode());
        userPO.setUpdatedAt(OffsetDateTime.now());
        sysUserMapper.updateById(userPO);
        logger.info("用户已注销账号，userId={}", userId);

        DeleteUserVO vo = new DeleteUserVO();
        vo.setUserId(userId);
        vo.setDeleted(Boolean.TRUE);
        return vo;
    }

    static String md5Hex(String rawPassword) {
        return DigestUtils.md5DigestAsHex(rawPassword.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean matchesPassword(String rawPassword, String storedHash) {
        if (rawPassword == null || storedHash == null || storedHash.isBlank()) {
            return false;
        }
        byte[] actual = md5Hex(rawPassword).getBytes(StandardCharsets.UTF_8);
        byte[] expected = storedHash.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(actual, expected);
    }

    private void ensureUsernameAvailable(String username, Long userId) {
        SysUserPO occupant = sysUserMapper.selectOne(
                new LambdaQueryWrapper<SysUserPO>()
                        .select(SysUserPO::getId)
                        .eq(SysUserPO::getUsername, username));
        if (occupant != null && !occupant.getId().equals(userId)) {
            throw BusinessException.of(ErrorCodeEnum.USERNAME_EXISTS);
        }
    }

    private SysUserPO requireUser(Long userId) {
        if (userId == null) {
            throw BusinessException.unauthorized("Unauthorized");
        }
        SysUserPO userPO = sysUserMapper.selectById(userId);
        if (userPO == null) {
            throw BusinessException.notFound("User not found");
        }
        return userPO;
    }
}
