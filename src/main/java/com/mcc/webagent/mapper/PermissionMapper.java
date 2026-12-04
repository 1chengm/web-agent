package com.mcc.webagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.model.po.PermissionPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 权限点表 {@code permissions} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Mapper
public interface PermissionMapper extends BaseMapper<PermissionPO> {
}
