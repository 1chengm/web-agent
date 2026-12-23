package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * 公开用户信息视图对象（不包含密码哈希等敏感字段）。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserVO {

    private Long id;

    private String email;

    private Boolean emailVerified;

    private String phone;

    private Boolean phoneVerified;

    private String nickname;

    private String avatarUrl;

    private String defaultModelRef;

    private Boolean hasPassword;

    @Builder.Default
    private List<String> roles = Collections.emptyList();

    @Builder.Default
    private List<OAuthBindingVO> oauthBindings = Collections.emptyList();
}
