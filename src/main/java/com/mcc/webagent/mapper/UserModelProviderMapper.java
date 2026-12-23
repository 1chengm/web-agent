package com.mcc.webagent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mcc.webagent.model.po.UserModelProviderPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户自定义模型供应商表 {@code user_model_provider} Mapper。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Mapper
public interface UserModelProviderMapper extends BaseMapper<UserModelProviderPO> {
}
