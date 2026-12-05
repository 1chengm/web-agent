package com.mcc.webagent.service;

import com.mcc.webagent.model.dto.ChannelBindConsumeResultDTO;
import com.mcc.webagent.model.param.ChannelBindByCodeParam;
import com.mcc.webagent.model.vo.ChannelBindCodeVO;
import com.mcc.webagent.model.vo.ChannelBindingVO;

import java.util.List;

/**
 * 全渠道统一反向 {@code /bind} 绑定码签发、原子消费、查询与解绑服务接口。
 *
 * @author web-agent
 * @since 2026-12-05
 */
public interface ChannelBindService {

    /**
     * 为当前登录用户生成一次性 8 位去易混字符反向绑定码并写入 Redis。
     */
    ChannelBindCodeVO generateBindCode(Long currentUserId);

    /**
     * 在 IM 侧通过 {@code /bind <code>} 原子消费绑定码，完成首次绑定或双边清理旧 DM 指针的丝滑换绑。
     */
    ChannelBindConsumeResultDTO bindByCode(ChannelBindByCodeParam param);

    /**
     * 查询当前登录用户已绑定的全部有效 IM 渠道身份列表。
     */
    List<ChannelBindingVO> listUserBindings(Long currentUserId);

    /**
     * 解绑当前登录用户的指定 IM 渠道绑定并物理清理其 DM 活跃会话指针（不触发 OAuth 防锁死限制）。
     */
    void unbindChannel(Long currentUserId, Long bindingId);
}
