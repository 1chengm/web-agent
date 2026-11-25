package com.mcc.webagent.chat.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.chat.entity.ChatTurnDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 对话轮次表 {@code chat_turn} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Mapper
public interface ChatTurnMapper extends BaseMapper<ChatTurnDO> {
}
