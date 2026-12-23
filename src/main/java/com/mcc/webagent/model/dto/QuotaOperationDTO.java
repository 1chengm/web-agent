package com.mcc.webagent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 通用资源配额操作统一入参 DTO（纯 POJO）：
 * 统一承载 {@code freeze} / {@code settle} / {@code release} / {@code grant} / {@code changeTier} 全部操作，
 * 与具体业务场景（对话轮次、优惠券、充值、后台调额）完全解耦。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class QuotaOperationDTO {

    /**
     * 目标用户主键 ID。
     */
    private Long userId;

    /**
     * 资源编码（留空默认 {@code LLM_TOKEN}）。
     */
    private String resourceCode;

    /**
     * 本次操作全局幂等键（如 {@code FREEZE:TURN:207} / {@code SETTLE:TURN:207} / {@code GRANT:...}；管理接口留空时服务端自动生成）。
     */
    private String bizNo;

    /**
     * 关联的原冻结幂等键（仅 {@code settle} / {@code release} 填写，数据库硬保证每笔冻结最多终结一次）。
     */
    private String freezeBizNo;

    /**
     * 操作数额（{@code freeze}=预期冻结额，{@code settle}=实耗扣减额，{@code grant}=总量增减差值可正可负）。
     */
    private Long amount;

    /**
     * 冻结最低可用门槛（仅 {@code freeze} 残额兜底用，留空取全局配置默认 1,000）。
     */
    private Long minRequiredAmount;

    /**
     * 目标配额等级（仅 {@code changeTier} 填写：{@code 0}=无限，{@code 1}=普通，{@code 2}=会员）。
     */
    private Integer quotaTier;

    /**
     * 调级时是否同步补齐目标等级默认基线（仅 {@code changeTier} 生效，默认 {@code true}，仅升不降）。
     */
    private Boolean syncBaseline;

    /**
     * 流水备注。
     */
    private String remark;
}
