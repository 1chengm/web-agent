package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;

/**
 * 通用用户管理分页条目视图对象（去 {@code Admin} 前缀，包含账号基础资料、角色、状态及配额摘要）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserSummaryVO {

    private Long id;

    private String email;

    private String nickname;

    private String avatarUrl;

    private Short status;

    @Builder.Default
    private List<String> roles = Collections.emptyList();

    private Integer quotaTier;

    private String quotaTierLabel;

    private Boolean unlimited;

    private Long totalAmount;

    private Long frozenAmount;

    private Long usedAmount;

    private Long availableAmount;

    private OffsetDateTime lastLoginAt;

    private OffsetDateTime createdAt;
}
