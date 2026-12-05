package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 反向 IM 渠道绑定码视图对象（个人中心生成后用户在 IM 回复 {@code /bind <code>}）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelBindCodeVO {

    /**
     * 8 位去易混字符一次性随机绑定码。
     */
    private String code;

    /**
     * 绑定码有效期（秒）。
     */
    private int expiresInSeconds;

    /**
     * 可直接复制发送至 IM 机器人的完整指令提示（如 {@code /bind A7K9P2M4}）。
     */
    private String commandHint;
}
