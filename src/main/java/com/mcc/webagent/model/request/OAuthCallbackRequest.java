package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 第三方 OAuth 回调提交请求入参。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
public class OAuthCallbackRequest {

    private String code;

    private String state;
}
