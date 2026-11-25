package com.mcc.webagent.auth.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.mcc.webagent.auth.AuthService;
import com.mcc.webagent.auth.JwtService;
import com.mcc.webagent.auth.dto.LoginRequestDTO;
import com.mcc.webagent.auth.dto.RegisterRequestDTO;
import com.mcc.webagent.auth.entity.SysUserDO;
import com.mcc.webagent.auth.mapper.SysUserMapper;
import com.mcc.webagent.auth.vo.LoginVO;
import com.mcc.webagent.auth.vo.RegisterVO;
import com.mcc.webagent.auth.vo.UserVO;
import com.mcc.webagent.common.ApiException;
import com.mcc.webagent.common.BeanCopyUtils;
import com.mcc.webagent.common.constant.ChatConsts;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.UserStatusEnum;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;

/**
 * 基于 {@code sys_user} 表、BCrypt 与 {@link JwtService} 的认证服务实现类。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Service
public class AuthServiceImpl implements AuthService {

    private final SysUserMapper sysUserMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    @Autowired
    public AuthServiceImpl(
            ObjectProvider<SysUserMapper> sysUserMapperProvider,
            PasswordEncoder passwordEncoder,
            JwtService jwtService) {
        this(sysUserMapperProvider.getIfAvailable(), passwordEncoder, jwtService);
    }

    public AuthServiceImpl(SysUserMapper sysUserMapper, PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.sysUserMapper = sysUserMapper;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    @Override
    public RegisterVO register(RegisterRequestDTO request) {
        if (request == null || request.getUsername() == null || request.getPassword() == null) {
            throw ApiException.of(ErrorCodeEnum.INVALID_CREDENTIALS);
        }
        String username = request.getUsername().trim();
        String password = request.getPassword();
        if (username.isEmpty() || username.length() > ChatConsts.MAX_USERNAME_LENGTH) {
            throw ApiException.of(ErrorCodeEnum.INVALID_USERNAME);
        }
        if (password.isBlank() || password.length() > ChatConsts.MAX_PASSWORD_LENGTH) {
            throw ApiException.of(ErrorCodeEnum.INVALID_PASSWORD);
        }

        SysUserMapper mapper = requireMapper();
        SysUserDO existing = mapper.selectOne(
                new LambdaQueryWrapper<SysUserDO>()
                        .select(SysUserDO::getId)
                        .eq(SysUserDO::getUsername, username));
        if (existing != null) {
            throw ApiException.of(ErrorCodeEnum.USERNAME_EXISTS);
        }

        OffsetDateTime now = OffsetDateTime.now();
        SysUserDO userDO = new SysUserDO();
        userDO.setUsername(username);
        userDO.setPasswordHash(passwordEncoder.encode(password));
        userDO.setStatus(UserStatusEnum.NORMAL.getCode());
        userDO.setCreatedAt(now);
        userDO.setUpdatedAt(now);

        try {
            mapper.insert(userDO);
        } catch (DuplicateKeyException e) {
            throw ApiException.of(ErrorCodeEnum.USERNAME_EXISTS);
        }

        UserVO userVO = BeanCopyUtils.copy(userDO, UserVO::new);
        return new RegisterVO(userVO);
    }

    @Override
    public LoginResult login(LoginRequestDTO request) {
        if (request == null || request.getUsername() == null || request.getPassword() == null) {
            throw ApiException.of(ErrorCodeEnum.INVALID_CREDENTIALS);
        }
        String username = request.getUsername().trim();
        String password = request.getPassword();
        if (username.isEmpty() || password.isEmpty()) {
            throw ApiException.of(ErrorCodeEnum.INVALID_CREDENTIALS);
        }

        SysUserDO userDO = requireMapper().selectOne(
                new LambdaQueryWrapper<SysUserDO>()
                        .select(SysUserDO::getId, SysUserDO::getUsername, SysUserDO::getPasswordHash,
                                SysUserDO::getAvatarUrl, SysUserDO::getStatus)
                        .eq(SysUserDO::getUsername, username));
        if (userDO == null || !UserStatusEnum.NORMAL.matches(userDO.getStatus())) {
            throw ApiException.unauthorized("Invalid username or password");
        }
        if (!passwordEncoder.matches(password, userDO.getPasswordHash())) {
            throw ApiException.unauthorized("Invalid username or password");
        }

        JwtService.IssuedToken issued = jwtService.issueToken(userDO.getId(), userDO.getUsername());
        UserVO userVO = BeanCopyUtils.copy(userDO, UserVO::new);
        return new LoginResult(new LoginVO(issued.token(), userVO), issued);
    }

    @Override
    public void logout(String bearerToken, String cookieToken) {
        if (bearerToken != null && !bearerToken.isBlank()) {
            jwtService.parseToken(bearerToken).ifPresent(u -> jwtService.revokeSession(u.jti()));
        }
        if (cookieToken != null && !cookieToken.isBlank() && !cookieToken.equals(bearerToken)) {
            jwtService.parseToken(cookieToken).ifPresent(u -> jwtService.revokeSession(u.jti()));
        }
    }

    private SysUserMapper requireMapper() {
        if (sysUserMapper == null) {
            throw new IllegalStateException("SysUserMapper 不可用");
        }
        return sysUserMapper;
    }
}
