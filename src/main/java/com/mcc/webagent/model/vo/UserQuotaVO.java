package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;

/**
 * 用户资源配额账户视图对象。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserQuotaVO {

    private Long userId;

    private String resourceCode;

    private Integer quotaTier;

    private String quotaTierLabel;

    private Boolean unlimited;

    private Long totalAmount;

    private Long frozenAmount;

    private Long usedAmount;

    /**
     * 可用额度 = {@code max(0, totalAmount - frozenAmount - usedAmount)}（无限等级为 {@code null} 或前端按 {@code unlimited} 展示）。
     */
    private Long availableAmount;

    private Double cacheReadDiscount;

    private OffsetDateTime updatedAt;
}
