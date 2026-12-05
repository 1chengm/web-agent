package com.mcc.webagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.model.po.ChannelTaskPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * IM 窗口轻量任务账本表 {@code channel_task} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Mapper
public interface ChannelTaskMapper extends BaseMapper<ChannelTaskPO> {
}
