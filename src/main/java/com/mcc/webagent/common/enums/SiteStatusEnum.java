package com.mcc.webagent.common.enums;

/**
 * 站点实体生命周期状态枚举（对应 {@code site.status}）。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum SiteStatusEnum {

    /**
     * 刚分配的空白站点，尚未产出构建版本。
     */
    EMPTY("EMPTY"),

    /**
     * 正在沙箱中执行构建。
     */
    BUILDING("BUILDING"),

    /**
     * 至少存在一个可预览的有效构建版本。
     */
    READY("READY"),

    /**
     * 最近一次构建或产物校验失败。
     */
    FAILED("FAILED");

    private final String code;

    SiteStatusEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
