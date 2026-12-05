package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;

/**
 * 用户已绑定的外部 IM 渠道身份视图对象。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelBindingVO {

    private Long id;

    private String channelType;

    private String appId;

    private String identityScope;

    private String externalGroupId;

    private String externalUserId;

    private String externalNickname;

    private OffsetDateTime lastActiveAt;

    private OffsetDateTime createdAt;
}
