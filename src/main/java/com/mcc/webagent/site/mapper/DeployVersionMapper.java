package com.mcc.webagent.site.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.site.entity.DeployVersionDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 站点部署版本表 {@code deploy_version} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Mapper
public interface DeployVersionMapper extends BaseMapper<DeployVersionDO> {
}
