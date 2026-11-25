package com.mcc.webagent.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.auth.entity.SysUserDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 系统用户表 {@code sys_user} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Mapper
public interface SysUserMapper extends BaseMapper<SysUserDO> {
}
