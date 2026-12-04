package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.RoleCodeEnum;
import com.mcc.webagent.common.enums.UserStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.mapper.RoleMapper;
import com.mcc.webagent.mapper.UserMapper;
import com.mcc.webagent.mapper.UserOAuthIdentityMapper;
import com.mcc.webagent.mapper.UserRoleMapper;
import com.mcc.webagent.model.po.RolePO;
import com.mcc.webagent.model.po.UserOAuthIdentityPO;
import com.mcc.webagent.model.po.UserPO;
import com.mcc.webagent.model.po.UserRolePO;
import com.mcc.webagent.model.vo.OAuthBindingVO;
import com.mcc.webagent.model.vo.UserVO;
import com.mcc.webagent.strategy.oauth.OAuthUserProfile;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 用户账号通用聚合与校验 Manager：
 * 集中承载活跃用户校验、默认 {@code USER} 角色分配、{@link UserVO} 装配（含角色与 OAuth 绑定）、
 * 邮箱/密码/昵称规范化与最近登录时间更新，解耦 {@code UserServiceImpl} 与 {@code OAuthServiceImpl}。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Component
@RequiredArgsConstructor
public class UserAccountManager {

    private static final Logger logger = LoggerFactory.getLogger(UserAccountManager.class);

    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}$");

    private final UserMapper userMapper;
    private final RoleMapper roleMapper;
    private final UserRoleMapper userRoleMapper;
    private final UserOAuthIdentityMapper oauthIdentityMapper;

    /**
     * 校验用户存在且状态为正常（{@code status == NORMAL}），否则抛出对应认证/禁用异常。
     */
    public UserPO requireActiveUser(Long userId) {
        if (userId == null) {
            throw BusinessException.of(ErrorCodeEnum.UNAUTHORIZED);
        }
        UserPO user = userMapper.selectById(userId);
        if (user == null) {
            throw BusinessException.of(ErrorCodeEnum.UNAUTHORIZED, "用户不存在或会话已失效");
        }
        if (!UserStatusEnum.NORMAL.matches(user.getStatus())) {
            throw BusinessException.of(ErrorCodeEnum.USER_DISABLED);
        }
        return user;
    }

    /**
     * 按标准化邮箱查询活跃用户（不存在返回 {@code null}）。
     */
    public UserPO findByEmail(String normalizedEmail) {
        if (normalizedEmail == null || normalizedEmail.isBlank()) {
            return null;
        }
        return userMapper.selectOne(new LambdaQueryWrapper<UserPO>()
                .eq(UserPO::getEmail, normalizedEmail));
    }

    /**
     * 为新注册用户分配默认 {@code USER} 角色（幂等防重）。
     */
    public void assignDefaultUserRole(Long userId) {
        if (userId == null) {
            return;
        }
        RolePO userRole = roleMapper.selectOne(new LambdaQueryWrapper<RolePO>()
                .eq(RolePO::getCode, RoleCodeEnum.USER.getCode())
                .eq(RolePO::getStatus, UserStatusEnum.NORMAL.getCode()));
        if (userRole == null || userRole.getId() == null) {
            logger.warn("未查询到默认 USER 角色，跳过角色分配，userId={}", userId);
            return;
        }
        OffsetDateTime now = OffsetDateTime.now();
        UserRolePO relation = new UserRolePO();
        relation.setUserId(userId);
        relation.setRoleId(userRole.getId());
        relation.setDeleteFlag(ChatConstant.DELETE_FLAG_ACTIVE);
        relation.setCreatedAt(now);
        relation.setUpdatedAt(now);
        try {
            userRoleMapper.insert(relation);
        } catch (DuplicateKeyException ignored) {
            // 并发幂等忽略
        }
    }

    /**
     * 更新用户 {@code last_login_at} 与 {@code updated_at}。
     */
    public void touchLastLoginAt(Long userId, OffsetDateTime now) {
        if (userId == null) {
            return;
        }
        OffsetDateTime ts = now != null ? now : OffsetDateTime.now();
        userMapper.update(null, new LambdaUpdateWrapper<UserPO>()
                .eq(UserPO::getId, userId)
                .set(UserPO::getLastLoginAt, ts)
                .set(UserPO::getUpdatedAt, ts));
    }

    /**
     * 聚合组装完整的 {@link UserVO}（含 {@code hasPassword}、{@code roles}、{@code oauthBindings}）。
     */
    public UserVO buildUserVO(UserPO user) {
        if (user == null) {
            return null;
        }
        List<String> roles = loadRoleCodes(user.getId());
        List<OAuthBindingVO> bindings = loadOAuthBindings(user.getId());
        boolean hasPassword = user.getPasswordHash() != null && !user.getPasswordHash().isBlank();

        return UserVO.builder()
                .id(user.getId())
                .email(user.getEmail())
                .emailVerified(Boolean.TRUE.equals(user.getEmailVerified()))
                .phone(user.getPhone())
                .phoneVerified(Boolean.TRUE.equals(user.getPhoneVerified()))
                .nickname(user.getNickname())
                .avatarUrl(user.getAvatarUrl())
                .hasPassword(hasPassword)
                .roles(roles)
                .oauthBindings(bindings)
                .build();
    }

    /**
     * 查询用户当前所有启用的角色编码列表。
     */
    public List<String> loadRoleCodes(Long userId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        List<UserRolePO> relations = userRoleMapper.selectList(new LambdaQueryWrapper<UserRolePO>()
                .eq(UserRolePO::getUserId, userId));
        if (relations == null || relations.isEmpty()) {
            return Collections.emptyList();
        }
        List<Long> roleIds = relations.stream()
                .map(UserRolePO::getRoleId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (roleIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<RolePO> roles = roleMapper.selectList(new LambdaQueryWrapper<RolePO>()
                .in(RolePO::getId, roleIds)
                .eq(RolePO::getStatus, UserStatusEnum.NORMAL.getCode()));
        if (roles == null || roles.isEmpty()) {
            return Collections.emptyList();
        }
        return roles.stream()
                .map(RolePO::getCode)
                .filter(Objects::nonNull)
                .toList();
    }

    /**
     * 查询用户当前有效的第三方 OAuth 绑定列表。
     */
    public List<OAuthBindingVO> loadOAuthBindings(Long userId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        List<UserOAuthIdentityPO> identities = oauthIdentityMapper.selectList(
                new LambdaQueryWrapper<UserOAuthIdentityPO>()
                        .eq(UserOAuthIdentityPO::getUserId, userId)
                        .orderByAsc(UserOAuthIdentityPO::getCreatedAt));
        if (identities == null || identities.isEmpty()) {
            return Collections.emptyList();
        }
        return identities.stream()
                .map(identity -> OAuthBindingVO.builder()
                        .provider(identity.getProvider())
                        .providerUsername(identity.getProviderUsername())
                        .providerNickname(identity.getProviderNickname())
                        .providerAvatar(identity.getProviderAvatar())
                        .boundAt(identity.getCreatedAt())
                        .build())
                .toList();
    }

    /**
     * 标准化（trim + lowercase）并校验邮箱格式与长度。
     */
    public String normalizeAndValidateEmail(String rawEmail) {
        if (rawEmail == null || rawEmail.isBlank()) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_EMAIL);
        }
        String normalized = rawEmail.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() > ChatConstant.MAX_EMAIL_LENGTH
                || !EMAIL_PATTERN.matcher(normalized).matches()) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_EMAIL);
        }
        return normalized;
    }

    /**
     * 校验密码长度（6-128 字符，不可全为空白）。
     */
    public void validatePassword(String rawPassword) {
        if (rawPassword == null
                || rawPassword.isBlank()
                || rawPassword.length() < ChatConstant.MIN_PASSWORD_LENGTH
                || rawPassword.length() > ChatConstant.MAX_PASSWORD_LENGTH) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PASSWORD);
        }
    }

    /**
     * 邮箱注册时解析展示昵称：填了则校验 1-64 字符；未填则默认取邮箱 {@code @} 前缀（截断至 64 字符）。
     */
    public String resolveEmailRegisterNickname(String rawNickname, String normalizedEmail) {
        if (rawNickname != null && !rawNickname.isBlank()) {
            String trimmed = rawNickname.trim();
            if (trimmed.length() > ChatConstant.MAX_NICKNAME_LENGTH) {
                throw BusinessException.of(ErrorCodeEnum.INVALID_NICKNAME);
            }
            return trimmed;
        }
        int atIndex = normalizedEmail != null ? normalizedEmail.indexOf('@') : -1;
        String prefix = atIndex > 0 ? normalizedEmail.substring(0, atIndex) : "User";
        return truncateNickname(prefix);
    }

    /**
     * GitHub 静默注册昵称优先级：{@code name} -> {@code login} -> {@code "GitHub_" + id}（截断至 64 字符）。
     */
    public String resolveOAuthNickname(OAuthUserProfile profile) {
        if (profile == null) {
            return "User";
        }
        if (profile.getNickname() != null && !profile.getNickname().isBlank()) {
            return truncateNickname(profile.getNickname().trim());
        }
        if (profile.getUsername() != null && !profile.getUsername().isBlank()) {
            return truncateNickname(profile.getUsername().trim());
        }
        String prefix = profile.getProvider() != null ? profile.getProvider().getCode() : "OAuth";
        if ("GITHUB".equalsIgnoreCase(prefix)) {
            prefix = "GitHub";
        }
        return truncateNickname(prefix + "_" + (profile.getProviderUserId() != null ? profile.getProviderUserId() : "user"));
    }

    public static String truncateNickname(String value) {
        if (value == null || value.isBlank()) {
            return "User";
        }
        String trimmed = value.trim();
        return trimmed.length() > ChatConstant.MAX_NICKNAME_LENGTH
                ? trimmed.substring(0, ChatConstant.MAX_NICKNAME_LENGTH)
                : trimmed;
    }
}
