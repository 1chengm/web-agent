package com.mcc.webagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.model.po.UserQuotaLedgerPO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 通用资源配额流水账本表 {@code user_quota_ledger} Mapper。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Mapper
public interface UserQuotaLedgerMapper extends BaseMapper<UserQuotaLedgerPO> {

    /**
     * PostgreSQL 事务安全幂等插入流水：
     * 同时覆盖 {@code uk_quota_ledger_biz_no} 与 {@code uk_quota_ledger_freeze_close}，
     * 冲突时返回 {@code 0} 而不抛异常，彻底避免 {@code 25P02} 事务中止。
     */
    @Insert("""
            INSERT INTO user_quota_ledger (
                user_id, resource_code, biz_no, freeze_biz_no, action_type,
                amount, released_frozen, available_after, remark, created_at
            ) VALUES (
                #{po.userId}, #{po.resourceCode}, #{po.bizNo}, #{po.freezeBizNo}, #{po.actionType},
                #{po.amount}, #{po.releasedFrozen}, #{po.availableAfter}, #{po.remark}, #{po.createdAt}
            )
            ON CONFLICT DO NOTHING
            """)
    int insertIgnore(@Param("po") UserQuotaLedgerPO po);
}
