package com.mcc.webagent.chat.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.chat.entity.ToolCallLogDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 工具调用审计日志表 {@code tool_call_log} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Mapper
public interface ToolCallLogMapper extends BaseMapper<ToolCallLogDO> {
}
