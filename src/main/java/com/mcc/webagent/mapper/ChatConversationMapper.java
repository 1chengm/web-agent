package com.mcc.webagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.model.po.ChatConversationPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 会话表 {@code chat_conversation} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Mapper
public interface ChatConversationMapper extends BaseMapper<ChatConversationPO> {
}
