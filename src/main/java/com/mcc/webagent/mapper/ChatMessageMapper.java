package com.mcc.webagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.model.po.ChatMessagePO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 聊天消息表 {@code chat_message} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Mapper
public interface ChatMessageMapper extends BaseMapper<ChatMessagePO> {
}
