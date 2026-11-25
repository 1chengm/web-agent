package com.mcc.webagent.site.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.site.entity.SiteDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 静态站点表 {@code site} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Mapper
public interface SiteMapper extends BaseMapper<SiteDO> {
}
