package com.mcc.webagent.common.enums;

import lombok.Getter;

/**
 * 通用资源配额流水动作类型枚举。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Getter
public enum QuotaActionTypeEnum {

    /**
     * 额度发放（注册初始化、等级升级补齐、优惠券/充值/管理员赠送）。
     */
    GRANT("GRANT"),

    /**
     * 业务开始前预冻结额度。
     */
    FREEZE("FREEZE"),

    /**
     * 业务终态按实耗结算（释放冻结 + 扣减实耗，多退少补）。
     */
    SETTLE("SETTLE"),

    /**
     * 业务未消耗或异常回滚，全额释放冻结额度。
     */
    RELEASE("RELEASE"),

    /**
     * 管理员手动扣减/冲正调整额度。
     */
    ADJUST("ADJUST");

    private final String code;

    QuotaActionTypeEnum(String code) {
        this.code = code;
    }
}
