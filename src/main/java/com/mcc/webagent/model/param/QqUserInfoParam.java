package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * QQ 互联拉取用户基础资料（{@code get_user_info}）参数对象。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class QqUserInfoParam {

    private String accessToken;

    private String appId;

    private String openId;
}
