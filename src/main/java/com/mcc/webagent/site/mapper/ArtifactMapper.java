package com.mcc.webagent.site.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.site.entity.ArtifactDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 产物记录表 {@code artifact} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Mapper
public interface ArtifactMapper extends BaseMapper<ArtifactDO> {
}
