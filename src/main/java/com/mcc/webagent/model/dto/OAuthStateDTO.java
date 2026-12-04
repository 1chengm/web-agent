package com.mcc.webagent.model.dto;

import com.mcc.webagent.common.enums.OAuthActionEnum;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 缓存在 Redis 中的 OAuth 一次性 {@code state} 载荷传输对象（DTO）。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class OAuthStateDTO {

    private OAuthActionEnum action;

    private String provider;

    private Long userId;

    private String redirect;
}
