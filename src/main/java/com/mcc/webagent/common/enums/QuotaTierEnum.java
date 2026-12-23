package com.mcc.webagent.common.enums;

import lombok.Getter;

import java.util.Optional;

/**
 * 用户资源配额等级数字枚举：
 * <ul>
 *   <li>{@code 0}：{@link #UNLIMITED} 无限额度（免冻结免扣减，系统群聊服务号等特权账号使用）</li>
 *   <li>{@code 1}：{@link #STANDARD} 普通默认用户（默认 5M）</li>
 *   <li>{@code 2}：{@link #PRO} 高级会员等级（默认 50M）</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Getter
public enum QuotaTierEnum {

    UNLIMITED(0, "无限额度"),
    STANDARD(1, "普通用户"),
    PRO(2, "高级会员");

    private final int code;
    private final String label;

    QuotaTierEnum(int code, String label) {
        this.code = code;
        this.label = label;
    }

    public boolean isUnlimited() {
        return this == UNLIMITED;
    }

    public static Optional<QuotaTierEnum> fromCode(Integer code) {
        if (code == null) {
            return Optional.empty();
        }
        for (QuotaTierEnum tier : values()) {
            if (tier.code == code) {
                return Optional.of(tier);
            }
        }
        return Optional.empty();
    }

    public static QuotaTierEnum fromCodeOrDefault(Integer code) {
        return fromCode(code).orElse(STANDARD);
    }
}
