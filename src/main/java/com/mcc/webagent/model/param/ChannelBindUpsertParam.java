package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * IM 渠道外部身份写入/刷新参数对象。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelBindUpsertParam {

    private Long userId;

    private String channelType;

    private String appId;

    private String identityScope;

    private String externalGroupId;

    private String externalUserId;

    private String unionId;

    private String externalNickname;
}
