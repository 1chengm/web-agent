package com.mcc.webagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.model.po.UserQuotaPO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 通用用户资源配额表 {@code user_quota} Mapper。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Mapper
public interface UserQuotaMapper extends BaseMapper<UserQuotaPO> {

    /**
     * PostgreSQL 事务安全幂等初始化写入（免疫唯一键冲突触发 {@code 25P02} 事务中止）。
     *
     * @return 实际插入行数（{@code 1} 表示新建，{@code 0} 表示已存在）
     */
    @Insert("""
            INSERT INTO user_quota (
                user_id, resource_code, quota_tier, total_amount, frozen_amount, used_amount, version, created_at, updated_at
            ) VALUES (
                #{po.userId}, #{po.resourceCode}, #{po.quotaTier}, #{po.totalAmount},
                #{po.frozenAmount}, #{po.usedAmount}, #{po.version}, #{po.createdAt}, #{po.updatedAt}
            )
            ON CONFLICT (user_id, resource_code) DO NOTHING
            """)
    int insertIgnore(@Param("po") UserQuotaPO po);

    /**
     * 按 {@code (user_id, resource_code)} 加单行排他行锁（{@code FOR UPDATE}），串行化同用户同资源的并发配额变更。
     */
    @Select("""
            SELECT id, user_id, resource_code, quota_tier, total_amount, frozen_amount, used_amount, version, created_at, updated_at
            FROM user_quota
            WHERE user_id = #{userId} AND resource_code = #{resourceCode}
            FOR UPDATE
            """)
    UserQuotaPO selectForUpdate(@Param("userId") Long userId, @Param("resourceCode") String resourceCode);
}
