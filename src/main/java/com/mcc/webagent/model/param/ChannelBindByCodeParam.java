package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * IM 渠道侧执行 {@code /bind <code>} 反向绑定码消费参数对象。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelBindByCodeParam {

    private String code;

    private String channelType;

    private String appId;

    private String identityScope;

    private String externalGroupId;

    private String externalUserId;

    private String unionId;

    private String externalNickname;
}
