package com.mcc.webagent.model.param;

import com.mcc.webagent.common.enums.MailPurposeEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 邮箱验证码邮件模板渲染参数对象。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class VerificationMailParam {

    private MailPurposeEnum purpose;

    private String to;

    private String code;

    private int ttlSeconds;

    private String brandName;

    private String siteUrl;

    private String logoUrl;
}
