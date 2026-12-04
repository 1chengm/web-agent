package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Resend 外部发信 HTTP 调用参数对象。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ResendMailParam {

    private String endpoint;

    private String apiKey;

    private String from;

    private String to;

    private String subject;

    private String textBody;

    private String htmlBody;
}
