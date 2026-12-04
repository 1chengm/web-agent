package com.mcc.webagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.model.po.RolePermissionPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 角色-权限关联表 {@code role_permissions} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Mapper
public interface RolePermissionMapper extends BaseMapper<RolePermissionPO> {
}
