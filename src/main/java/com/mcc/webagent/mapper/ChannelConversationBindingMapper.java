package com.mcc.webagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.model.po.ChannelConversationBindingPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * IM 聊天窗口活跃会话指针表 {@code channel_conversation_binding} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Mapper
public interface ChannelConversationBindingMapper extends BaseMapper<ChannelConversationBindingPO> {
}
