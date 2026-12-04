package com.mcc.webagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.model.po.UserOAuthIdentityPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 第三方 OAuth 身份绑定表 {@code user_oauth_identities} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Mapper
public interface UserOAuthIdentityMapper extends BaseMapper<UserOAuthIdentityPO> {
}
