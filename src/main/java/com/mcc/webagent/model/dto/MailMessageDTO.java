package com.mcc.webagent.model.dto;

import com.mcc.webagent.common.enums.MailPurposeEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 跨策略层与发信防腐层传递的统一邮件消息传输对象（DTO）。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MailMessageDTO {

    private String to;

    private String subject;

    private String textBody;

    private String htmlBody;

    private MailPurposeEnum purpose;

    private String code;
}
