package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 邮箱验证码发送结果视图对象。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class EmailCodeSendVO {

    /**
     * 再次发送冷却时长（秒）。
     */
    private int cooldownSeconds;

    /**
     * 验证码有效时长（秒）。
     */
    private int expireSeconds;
}
