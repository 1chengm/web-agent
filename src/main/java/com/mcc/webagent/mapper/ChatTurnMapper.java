package com.mcc.webagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.model.dto.DailyUsageAggDTO;
import com.mcc.webagent.model.po.ChatTurnPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 对话轮次表 {@code chat_turn} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Mapper
public interface ChatTurnMapper extends BaseMapper<ChatTurnPO> {

    /**
     * 按 {@code Asia/Shanghai} 自然日在 PostgreSQL 端直接聚合用户 Token 与步数消耗（命中 {@code idx_turn_user_time}，不扫 JSONB）。
     */
    @Select("""
            SELECT to_char(created_at AT TIME ZONE 'Asia/Shanghai', 'YYYY-MM-DD') AS day,
                   COUNT(*) AS turn_count,
                   COALESCE(SUM(step_count), 0) AS step_count,
                   COALESCE(SUM(prompt_tokens), 0) AS prompt_tokens,
                   COALESCE(SUM(completion_tokens), 0) AS completion_tokens,
                   COALESCE(SUM(cached_tokens), 0) AS cached_tokens,
                   COALESCE(SUM(cache_creation_tokens), 0) AS cache_creation_tokens,
                   COALESCE(SUM(reasoning_tokens), 0) AS reasoning_tokens
              FROM chat_turn
             WHERE user_id = #{userId}
               AND created_at >= #{since}
             GROUP BY 1
             ORDER BY 1 ASC
            """)
    List<DailyUsageAggDTO> selectDailyUsageByUser(
            @Param("userId") Long userId, @Param("since") OffsetDateTime since);
}
