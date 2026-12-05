package com.mcc.webagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.model.po.ChannelUserIdentityPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * IM 渠道外部身份绑定表 {@code channel_user_identity} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Mapper
public interface ChannelUserIdentityMapper extends BaseMapper<ChannelUserIdentityPO> {
}
