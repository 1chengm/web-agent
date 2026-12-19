package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.RoleCodeEnum;
import com.mcc.webagent.common.enums.UserStatusEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.mapper.RoleMapper;
import com.mcc.webagent.mapper.UserMapper;
import com.mcc.webagent.mapper.UserOAuthIdentityMapper;
import com.mcc.webagent.mapper.UserRoleMapper;
import com.mcc.webagent.model.dto.UserCreateDTO;
import com.mcc.webagent.model.dto.UserUpdateDTO;
import com.mcc.webagent.model.po.RolePO;
import com.mcc.webagent.model.po.UserOAuthIdentityPO;
import com.mcc.webagent.model.po.UserPO;
import com.mcc.webagent.model.po.UserRolePO;
import com.mcc.webagent.model.vo.OAuthBindingVO;
import com.mcc.webagent.model.vo.UserVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 用户账号多表聚合 Manager：
 * 提供标准原子 CRUD（{@code find*} / {@code list*} / {@code insert*} / {@code update*} / {@code getUserVO}），
 * 统一通过 {@link BeanCopyUtils} 完成 DTO/PO/VO 转换，时间戳在底层原子方法及 {@code AuditMetaObjectHandler} 自动填充。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class UserAccountManager {


    private final UserMapper userMapper;

    private final RoleMapper roleMapper;

    private final UserRoleMapper userRoleMapper;

    private final UserOAuthIdentityMapper oauthIdentityMapper;

    /**
     * 按主键查询活跃用户（不存在或已禁用时抛出业务异常）。
     */
    public UserPO findActiveUserById(Long userId) {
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
    public UserPO findUserByEmail(String normalizedEmail) {
        if (!StringUtils.hasText(normalizedEmail)) {
            return null;
        }
        return userMapper.selectOne(new LambdaQueryWrapper<UserPO>()
                .eq(UserPO::getEmail, normalizedEmail));
    }

    /**
     * 插入新用户记录（{@link UserCreateDTO} -> {@link UserPO}）并自动插入默认 {@code USER} 角色关联。
     */
    public UserPO insertUser(UserCreateDTO dto) {
        OffsetDateTime now = OffsetDateTime.now();
        UserPO user = BeanCopyUtils.copy(dto, UserPO::new);
        user.setEmailVerified(Boolean.TRUE.equals(user.getEmailVerified()));
        user.setPhoneVerified(Boolean.TRUE.equals(user.getPhoneVerified()));
        user.setStatus(UserStatusEnum.NORMAL.getCode());
        user.setDeleteFlag(ChatConstant.DELETE_FLAG_ACTIVE);
        user.setLastLoginAt(now);
        user.setCreatedAt(now);
        user.setUpdatedAt(now);

        userMapper.insert(user);
        insertDefaultUserRole(user.getId());
        return user;
    }

    /**
     * 为新用户插入默认 {@code USER} 角色关联（幂等防重）。
     */
    public void insertDefaultUserRole(Long userId) {
        if (userId == null) {
            return;
        }
        RolePO userRole = roleMapper.selectOne(new LambdaQueryWrapper<RolePO>()
                .eq(RolePO::getCode, RoleCodeEnum.USER.getCode())
                .eq(RolePO::getStatus, UserStatusEnum.NORMAL.getCode()));
        if (userRole == null || userRole.getId() == null) {
            log.warn("未查询到默认 USER 角色，跳过角色分配，userId={}", userId);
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
     * 通用用户局部更新方法：基于 {@link UserUpdateDTO} 拷贝非空字段并自动刷新 {@code updatedAt}。
     */
    public void updateUser(UserUpdateDTO dto) {
        if (dto == null || dto.getId() == null) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now();
        if (dto.isClearAvatar()) {
            LambdaUpdateWrapper<UserPO> wrapper = new LambdaUpdateWrapper<UserPO>()
                    .eq(UserPO::getId, dto.getId())
                    .set(UserPO::getAvatarUrl, null)
                    .set(UserPO::getUpdatedAt, now);
            if (dto.getNickname() != null) {
                wrapper.set(UserPO::getNickname, dto.getNickname());
            }
            userMapper.update(null, wrapper);
            return;
        }
        UserPO entity = BeanCopyUtils.copy(dto, UserPO::new);
        entity.setUpdatedAt(now);
        userMapper.updateById(entity);
    }

    /**
     * 通过 {@link BeanCopyUtils} 组装完整 {@link UserVO}（含角色与第三方绑定列表）。
     */
    public UserVO getUserVO(UserPO user) {
        if (user == null) {
            return null;
        }
        UserVO vo = BeanCopyUtils.copy(user, UserVO::new);
        vo.setEmailVerified(Boolean.TRUE.equals(user.getEmailVerified()));
        vo.setPhoneVerified(Boolean.TRUE.equals(user.getPhoneVerified()));
        vo.setHasPassword(StringUtils.hasText(user.getPasswordHash()));
        vo.setRoles(listRoleCodesByUserId(user.getId()));
        vo.setOauthBindings(listOAuthBindingsByUserId(user.getId()));
        return vo;
    }

    /**
     * 查询用户当前所有启用的角色编码列表。
     */
    public List<String> listRoleCodesByUserId(Long userId) {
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
     * 判断指定活跃用户是否具备目标 RBAC 角色（实时查库，确保撤权即时生效）。
     */
    public boolean hasRole(Long userId, RoleCodeEnum targetRole) {
        if (userId == null || targetRole == null) {
            return false;
        }
        UserPO user = findActiveUserById(userId);
        List<String> codes = listRoleCodesByUserId(user.getId());
        for (String code : codes) {
            if (targetRole.getCode().equalsIgnoreCase(code)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 查询用户当前有效的第三方 OAuth 绑定 VO 列表。
     */
    public List<OAuthBindingVO> listOAuthBindingsByUserId(Long userId) {
        List<UserOAuthIdentityPO> identities = listOAuthIdentitiesByUserId(userId);
        if (identities.isEmpty()) {
            return Collections.emptyList();
        }
        return identities.stream()
                .map(identity -> {
                    OAuthBindingVO vo = BeanCopyUtils.copy(identity, OAuthBindingVO::new);
                    vo.setBoundAt(identity.getCreatedAt());
                    return vo;
                })
                .toList();
    }

    public List<UserOAuthIdentityPO> listOAuthIdentitiesByUserId(Long userId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        List<UserOAuthIdentityPO> identities = oauthIdentityMapper.selectList(
                buildOAuthIdentityQueryWrapper(userId, null, null, null, true));
        return identities != null ? identities : Collections.emptyList();
    }

    public UserOAuthIdentityPO findOAuthIdentityByProviderUid(String provider, String appId, String providerUserId) {
        return oauthIdentityMapper.selectOne(
                buildOAuthIdentityQueryWrapper(null, provider, appId != null ? appId : "", providerUserId, false));
    }

    public UserOAuthIdentityPO findOAuthIdentityByUserAndProvider(Long userId, String provider, String appId) {
        return oauthIdentityMapper.selectOne(
                buildOAuthIdentityQueryWrapper(userId, provider, appId != null ? appId : "", null, false));
    }

    public void insertOAuthIdentity(UserOAuthIdentityPO po) {
        oauthIdentityMapper.insert(po);
    }

    public void updateOAuthIdentityById(UserOAuthIdentityPO patch) {
        oauthIdentityMapper.updateById(patch);
    }

    public void deleteOAuthIdentity(Long identityId, Long userId) {
        UserOAuthIdentityPO patch = new UserOAuthIdentityPO();
        patch.setDeleteFlag(ChatConstant.DELETE_FLAG_DELETED);
        patch.setUpdatedAt(OffsetDateTime.now());
        oauthIdentityMapper.update(patch, Wrappers.<UserOAuthIdentityPO>lambdaUpdate()
                .eq(UserOAuthIdentityPO::getId, identityId)
                .eq(UserOAuthIdentityPO::getUserId, userId));
    }

    private LambdaQueryWrapper<UserOAuthIdentityPO> buildOAuthIdentityQueryWrapper(
            Long userId, String provider, String appId, String providerUserId, boolean orderByCreatedAsc) {
        return Wrappers.<UserOAuthIdentityPO>lambdaQuery()
                .eq(userId != null, UserOAuthIdentityPO::getUserId, userId)
                .eq(StringUtils.hasText(provider), UserOAuthIdentityPO::getProvider, provider)
                .eq(appId != null, UserOAuthIdentityPO::getProviderAppId, appId)
                .eq(StringUtils.hasText(providerUserId), UserOAuthIdentityPO::getProviderUserId, providerUserId)
                .orderByAsc(orderByCreatedAsc, UserOAuthIdentityPO::getCreatedAt);
    }
}
