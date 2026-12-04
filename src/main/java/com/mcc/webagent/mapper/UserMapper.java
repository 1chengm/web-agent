package com.mcc.webagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.model.po.UserPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户表 {@code users} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Mapper
public interface UserMapper extends BaseMapper<UserPO> {
}
