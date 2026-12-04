package com.mcc.webagent.common.enums;

/**
 * 内置 RBAC 角色编码枚举（对应 {@code roles.code}）。
 *
 * @author web-agent
 * @since 2026-12-04
 */
public enum RoleCodeEnum {

    USER("USER"),
    ADMIN("ADMIN");

    private final String code;

    RoleCodeEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
