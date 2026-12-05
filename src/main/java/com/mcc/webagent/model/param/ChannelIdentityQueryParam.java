package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * IM 渠道外部身份查询参数对象。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelIdentityQueryParam {

    private String channelType;

    private String appId;

    private String identityScope;

    private String externalGroupId;

    private String externalUserId;
}
