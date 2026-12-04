package com.mcc.webagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.model.po.RolePO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 角色表 {@code roles} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Mapper
public interface RoleMapper extends BaseMapper<RolePO> {
}
