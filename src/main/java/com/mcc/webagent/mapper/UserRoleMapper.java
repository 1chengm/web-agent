package com.mcc.webagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.model.po.UserRolePO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户-角色关联表 {@code user_roles} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Mapper
public interface UserRoleMapper extends BaseMapper<UserRolePO> {
}
