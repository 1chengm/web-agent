package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.mcc.webagent.mapper.UserQuotaLedgerMapper;
import com.mcc.webagent.mapper.UserQuotaMapper;
import com.mcc.webagent.model.po.UserQuotaLedgerPO;
import com.mcc.webagent.model.po.UserQuotaPO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 通用资源配额双表持久化 Manager：
 * 收口 {@code user_quota} 与 {@code user_quota_ledger} 的标准原子 CRUD、
 * PostgreSQL {@code ON CONFLICT DO NOTHING} 幂等写入与单行 {@code FOR UPDATE} 排他行锁。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Component
@RequiredArgsConstructor
public class UserQuotaManager {

    private final UserQuotaMapper quotaMapper;
    private final UserQuotaLedgerMapper ledgerMapper;

    public UserQuotaPO findQuota(Long userId, String resourceCode) {
        if (userId == null || !StringUtils.hasText(resourceCode)) {
            return null;
        }
        return quotaMapper.selectOne(Wrappers.<UserQuotaPO>lambdaQuery()
                .eq(UserQuotaPO::getUserId, userId)
                .eq(UserQuotaPO::getResourceCode, resourceCode));
    }

    public Map<Long, UserQuotaPO> mapQuotasByUserIds(List<Long> userIds, String resourceCode) {
        if (CollectionUtils.isEmpty(userIds) || !StringUtils.hasText(resourceCode)) {
            return Collections.emptyMap();
        }
        List<UserQuotaPO> rows = quotaMapper.selectList(Wrappers.<UserQuotaPO>lambdaQuery()
                .in(UserQuotaPO::getUserId, userIds)
                .eq(UserQuotaPO::getResourceCode, resourceCode));
        if (rows == null || rows.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Long, UserQuotaPO> map = new LinkedHashMap<>(rows.size() * 2);
        for (UserQuotaPO row : rows) {
            if (row != null && row.getUserId() != null) {
                map.put(row.getUserId(), row);
            }
        }
        return map;
    }

    public List<Long> listUserIdsByTier(String resourceCode, Integer quotaTier) {
        if (!StringUtils.hasText(resourceCode) || quotaTier == null) {
            return Collections.emptyList();
        }
        List<UserQuotaPO> rows = quotaMapper.selectList(Wrappers.<UserQuotaPO>lambdaQuery()
                .select(UserQuotaPO::getUserId)
                .eq(UserQuotaPO::getResourceCode, resourceCode)
                .eq(UserQuotaPO::getQuotaTier, quotaTier));
        if (rows == null || rows.isEmpty()) {
            return Collections.emptyList();
        }
        return rows.stream().map(UserQuotaPO::getUserId).distinct().toList();
    }

    public boolean insertQuotaIgnore(UserQuotaPO po) {
        OffsetDateTime now = OffsetDateTime.now();
        if (po.getCreatedAt() == null) {
            po.setCreatedAt(now);
        }
        if (po.getUpdatedAt() == null) {
            po.setUpdatedAt(now);
        }
        if (po.getVersion() == null) {
            po.setVersion(0);
        }
        return quotaMapper.insertIgnore(po) > 0;
    }

    public UserQuotaPO selectQuotaForUpdate(Long userId, String resourceCode) {
        return quotaMapper.selectForUpdate(userId, resourceCode);
    }

    public void updateQuotaById(UserQuotaPO po) {
        po.setUpdatedAt(OffsetDateTime.now());
        quotaMapper.updateById(po);
    }

    public UserQuotaLedgerPO findLedgerByBizNo(String bizNo) {
        if (!StringUtils.hasText(bizNo)) {
            return null;
        }
        return ledgerMapper.selectOne(Wrappers.<UserQuotaLedgerPO>lambdaQuery()
                .eq(UserQuotaLedgerPO::getBizNo, bizNo));
    }

    public UserQuotaLedgerPO findLedgerByFreezeBizNo(String freezeBizNo) {
        if (!StringUtils.hasText(freezeBizNo)) {
            return null;
        }
        return ledgerMapper.selectOne(Wrappers.<UserQuotaLedgerPO>lambdaQuery()
                .eq(UserQuotaLedgerPO::getFreezeBizNo, freezeBizNo));
    }

    public boolean insertLedgerIgnore(UserQuotaLedgerPO po) {
        if (po.getCreatedAt() == null) {
            po.setCreatedAt(OffsetDateTime.now());
        }
        if (po.getReleasedFrozen() == null) {
            po.setReleasedFrozen(0L);
        }
        return ledgerMapper.insertIgnore(po) > 0;
    }

    public long countLedgers(Long userId, String resourceCode) {
        return countLedgers(userId, resourceCode, Collections.emptyList());
    }

    public long countLedgers(Long userId, String resourceCode, List<String> excludeActionTypes) {
        Long count = ledgerMapper.selectCount(buildLedgerQuery(userId, resourceCode, excludeActionTypes));
        return count != null ? count : 0L;
    }

    public List<UserQuotaLedgerPO> listLedgersPage(Long userId, String resourceCode, int page, int size) {
        return listLedgersPage(userId, resourceCode, Collections.emptyList(), page, size);
    }

    public List<UserQuotaLedgerPO> listLedgersPage(
            Long userId, String resourceCode, List<String> excludeActionTypes, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(100, size));
        int offset = (safePage - 1) * safeSize;
        List<UserQuotaLedgerPO> rows = ledgerMapper.selectList(
                buildLedgerQuery(userId, resourceCode, excludeActionTypes)
                        .orderByDesc(UserQuotaLedgerPO::getCreatedAt)
                        .orderByDesc(UserQuotaLedgerPO::getId)
                        .last("LIMIT " + safeSize + " OFFSET " + offset));
        return rows != null ? rows : Collections.emptyList();
    }

    private LambdaQueryWrapper<UserQuotaLedgerPO> buildLedgerQuery(
            Long userId, String resourceCode, List<String> excludeActionTypes) {
        return Wrappers.<UserQuotaLedgerPO>lambdaQuery()
                .eq(userId != null, UserQuotaLedgerPO::getUserId, userId)
                .eq(StringUtils.hasText(resourceCode), UserQuotaLedgerPO::getResourceCode, resourceCode)
                .notIn(!CollectionUtils.isEmpty(excludeActionTypes), UserQuotaLedgerPO::getActionType, excludeActionTypes);
    }
}
