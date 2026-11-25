package com.mcc.webagent.auth.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.mcc.webagent.auth.JwtService;
import com.mcc.webagent.auth.UserService;
import com.mcc.webagent.auth.dto.DeleteUserRequestDTO;
import com.mcc.webagent.auth.dto.UpdateUserRequestDTO;
import com.mcc.webagent.auth.entity.SysUserDO;
import com.mcc.webagent.auth.mapper.SysUserMapper;
import com.mcc.webagent.auth.vo.DeleteUserVO;
import com.mcc.webagent.auth.vo.UserVO;
import com.mcc.webagent.common.ApiException;
import com.mcc.webagent.common.constant.ChatConsts;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.UserStatusEnum;
import com.mcc.webagent.file.FileStorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;

/**
 * 用户业务服务实现：账号字段查询与修改、账号注销。
 * <p>
 * 注销采用逻辑删除（{@code status=0}）：{@code chat_conversation} / {@code site} 等业务表通过外键
 * 引用 {@code sys_user}，物理删除会破坏历史数据归属；注销后该账号无法登录、所有会话立即失效。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Service
public class UserServiceImpl implements UserService {

    private static final Logger logger = LoggerFactory.getLogger(UserServiceImpl.class);

    private final SysUserMapper sysUserMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final FileStorageService fileStorageService;

    public UserServiceImpl(
            ObjectProvider<SysUserMapper> sysUserMapperProvider,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            ObjectProvider<FileStorageService> fileStorageServiceProvider) {
        this.sysUserMapper = sysUserMapperProvider.getIfAvailable();
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.fileStorageService = fileStorageServiceProvider.getIfAvailable();
    }

    @Override
    public UserVO getUser(Long userId) {
        return toVo(requireUser(userId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserVO updateUser(Long userId, UpdateUserRequestDTO request) {
        if (request == null) {
            throw ApiException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        SysUserDO userDO = requireUser(userId);
        boolean changed = false;
        String replacedAvatarUrl = null;

        if (request.getUsername() != null) {
            String username = request.getUsername().trim();
            if (username.isEmpty() || username.length() > ChatConsts.MAX_USERNAME_LENGTH) {
                throw ApiException.of(ErrorCodeEnum.INVALID_USERNAME);
            }
            if (!username.equals(userDO.getUsername())) {
                ensureUsernameAvailable(username, userId);
                userDO.setUsername(username);
                changed = true;
            }
        }

        if (request.getAvatarUrl() != null) {
            String avatarUrl = request.getAvatarUrl().trim();
            if (avatarUrl.length() > ChatConsts.MAX_AVATAR_URL_LENGTH) {
                throw ApiException.of(ErrorCodeEnum.INVALID_PARAM, "头像地址过长");
            }
            if (!avatarUrl.equals(userDO.getAvatarUrl())) {
                replacedAvatarUrl = userDO.getAvatarUrl();
                userDO.setAvatarUrl(avatarUrl.isEmpty() ? null : avatarUrl);
                changed = true;
            }
        }

        if (changed) {
            userDO.setUpdatedAt(OffsetDateTime.now());
            try {
                requireMapper().updateById(userDO);
            } catch (DuplicateKeyException e) {
                throw ApiException.of(ErrorCodeEnum.USERNAME_EXISTS);
            }
            // 数据库更新成功后再清理旧头像对象，删除失败仅告警不影响本次修改
            if (replacedAvatarUrl != null && !replacedAvatarUrl.isBlank() && fileStorageService != null) {
                fileStorageService.deleteByUrl(replacedAvatarUrl);
            }
        }
        return toVo(requireUser(userId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DeleteUserVO deleteUser(Long userId, String jti, DeleteUserRequestDTO request) {
        if (request == null || request.getPassword() == null || request.getPassword().isEmpty()) {
            throw ApiException.of(ErrorCodeEnum.INVALID_CREDENTIALS);
        }
        SysUserDO userDO = requireUser(userId);
        if (!passwordEncoder.matches(request.getPassword(), userDO.getPasswordHash())) {
            // 已登录状态下的二次校验失败属于参数错误，不能返回 401，否则前端会误判为会话失效并强制登出
            throw ApiException.of(ErrorCodeEnum.INVALID_PASSWORD, "密码不正确");
        }

        userDO.setStatus(UserStatusEnum.DISABLED.getCode());
        userDO.setUpdatedAt(OffsetDateTime.now());
        requireMapper().updateById(userDO);

        // 吊销该账号全部活跃会话（含其他设备），注销后立即失效
        jwtService.revokeUserSessions(userId);
        if (jti != null && !jti.isBlank()) {
            jwtService.revokeSession(jti);
        }
        logger.info("用户已注销账号，userId={}", userId);

        DeleteUserVO vo = new DeleteUserVO();
        vo.setUserId(userId);
        vo.setDeleted(Boolean.TRUE);
        return vo;
    }

    /**
     * 校验用户名未被其他账号占用。
     */
    private void ensureUsernameAvailable(String username, Long userId) {
        SysUserDO occupant = requireMapper().selectOne(
                new LambdaQueryWrapper<SysUserDO>()
                        .select(SysUserDO::getId)
                        .eq(SysUserDO::getUsername, username));
        if (occupant != null && !occupant.getId().equals(userId)) {
            throw ApiException.of(ErrorCodeEnum.USERNAME_EXISTS);
        }
    }

    private SysUserDO requireUser(Long userId) {
        if (userId == null) {
            throw ApiException.unauthorized("Unauthorized");
        }
        SysUserDO userDO = requireMapper().selectById(userId);
        if (userDO == null) {
            throw ApiException.notFound("User not found");
        }
        return userDO;
    }

    private SysUserMapper requireMapper() {
        if (sysUserMapper == null) {
            throw new IllegalStateException("SysUserMapper 不可用");
        }
        return sysUserMapper;
    }

    private static UserVO toVo(SysUserDO userDO) {
        UserVO vo = new UserVO();
        vo.setId(userDO.getId());
        vo.setUsername(userDO.getUsername());
        vo.setAvatarUrl(userDO.getAvatarUrl());
        return vo;
    }
}