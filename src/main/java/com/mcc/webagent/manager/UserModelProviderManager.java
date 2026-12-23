package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.mcc.webagent.common.constant.ChatConstant;
import com.mcc.webagent.mapper.UserModelProviderMapper;
import com.mcc.webagent.model.po.UserModelProviderPO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;

/**
 * 用户自定义模型供应商持久化 Manager：
 * 收口 {@code user_model_provider} 的标准原子 CRUD，所有读写均严格带 {@code userId} 租户隔离。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Component
@RequiredArgsConstructor
public class UserModelProviderManager {

    private final UserModelProviderMapper providerMapper;

    public List<UserModelProviderPO> listByUserId(Long userId) {
        if (userId == null || userId <= 0L) {
            return Collections.emptyList();
        }
        List<UserModelProviderPO> rows = providerMapper.selectList(Wrappers.<UserModelProviderPO>lambdaQuery()
                .eq(UserModelProviderPO::getUserId, userId)
                .orderByDesc(UserModelProviderPO::getUpdatedAt)
                .orderByDesc(UserModelProviderPO::getId));
        return rows != null ? rows : Collections.emptyList();
    }

    public List<UserModelProviderPO> listEnabledByUserId(Long userId) {
        if (userId == null || userId <= 0L) {
            return Collections.emptyList();
        }
        List<UserModelProviderPO> rows = providerMapper.selectList(Wrappers.<UserModelProviderPO>lambdaQuery()
                .eq(UserModelProviderPO::getUserId, userId)
                .eq(UserModelProviderPO::getEnabled, Boolean.TRUE)
                .orderByAsc(UserModelProviderPO::getCreatedAt)
                .orderByAsc(UserModelProviderPO::getId));
        return rows != null ? rows : Collections.emptyList();
    }

    public UserModelProviderPO findOwnedById(Long userId, Long id) {
        if (userId == null || userId <= 0L || id == null || id <= 0L) {
            return null;
        }
        return providerMapper.selectOne(Wrappers.<UserModelProviderPO>lambdaQuery()
                .eq(UserModelProviderPO::getId, id)
                .eq(UserModelProviderPO::getUserId, userId));
    }

    public UserModelProviderPO findOwnedByCode(Long userId, String providerCode) {
        if (userId == null || userId <= 0L || !StringUtils.hasText(providerCode)) {
            return null;
        }
        return providerMapper.selectOne(Wrappers.<UserModelProviderPO>lambdaQuery()
                .eq(UserModelProviderPO::getUserId, userId)
                .eq(UserModelProviderPO::getProviderCode, providerCode.trim()));
    }

    public long countByUserId(Long userId) {
        if (userId == null || userId <= 0L) {
            return 0L;
        }
        Long count = providerMapper.selectCount(Wrappers.<UserModelProviderPO>lambdaQuery()
                .eq(UserModelProviderPO::getUserId, userId));
        return count != null ? count : 0L;
    }

    public void insertProvider(UserModelProviderPO po) {
        OffsetDateTime now = OffsetDateTime.now();
        po.setDeleteFlag(ChatConstant.DELETE_FLAG_ACTIVE);
        if (po.getEnabled() == null) {
            po.setEnabled(Boolean.TRUE);
        }
        if (po.getCreatedAt() == null) {
            po.setCreatedAt(now);
        }
        po.setUpdatedAt(now);
        providerMapper.insert(po);
    }

    public void updateProvider(UserModelProviderPO po) {
        po.setUpdatedAt(OffsetDateTime.now());
        providerMapper.updateById(po);
    }

    public void deleteOwnedProvider(Long userId, Long id) {
        UserModelProviderPO patch = new UserModelProviderPO();
        patch.setDeleteFlag(ChatConstant.DELETE_FLAG_DELETED);
        patch.setUpdatedAt(OffsetDateTime.now());
        providerMapper.update(patch, Wrappers.<UserModelProviderPO>lambdaUpdate()
                .eq(UserModelProviderPO::getId, id)
                .eq(UserModelProviderPO::getUserId, userId));
    }
}
