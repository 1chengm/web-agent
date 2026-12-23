package com.mcc.webagent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;

/**
 * 通用用户更新传输对象（DTO）：
 * 非空字段通过 {@link com.mcc.webagent.common.util.BeanCopyUtils} 拷贝至 {@link com.mcc.webagent.model.po.UserPO} 按需局部更新，
 * 避免针对单一字段（如 {@code lastLoginAt}、{@code passwordHash}、{@code email}）散落专用更新方法。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserUpdateDTO {

    private Long id;

    private String email;

    private Boolean emailVerified;

    private String phone;

    private Boolean phoneVerified;

    private String passwordHash;

    private String nickname;

    private String avatarUrl;

    /**
     * 显式将 {@code avatar_url} 清空为 {@code null} 时置为 {@code true}。
     */
    private boolean clearAvatar;

    private String defaultModelRef;

    /**
     * 显式将 {@code default_model_ref} 清空为 {@code null}（恢复平台默认）时置为 {@code true}。
     */
    private boolean clearDefaultModelRef;

    private Short status;

    private OffsetDateTime lastLoginAt;
}
