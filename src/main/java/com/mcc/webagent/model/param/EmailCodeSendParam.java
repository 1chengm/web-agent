package com.mcc.webagent.model.param;

import com.mcc.webagent.common.enums.MailPurposeEnum;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 发送邮箱验证码参数对象。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class EmailCodeSendParam {

    private MailPurposeEnum purpose;

    private String email;

    private String clientIp;
}
