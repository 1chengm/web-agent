package com.mcc.webagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.model.po.PptDeckPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * PPT 演示文稿主表 {@code ppt_deck} MyBatis-Plus 数据访问接口。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Mapper
public interface PptDeckMapper extends BaseMapper<PptDeckPO> {
}
