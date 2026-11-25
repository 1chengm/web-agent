package com.mcc.webagent.common.enums;

import java.util.Objects;

/**
 * 用户账号状态枚举（对应 {@code sys_user.status}）。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public enum UserStatusEnum {

    /**
     * 已禁用账号，禁止登录。
     */
    DISABLED((short) 0),

    /**
     * 正常可用账号。
     */
    NORMAL((short) 1);

    private final short code;

    UserStatusEnum(short code) {
        this.code = code;
    }

    public short getCode() {
        return code;
    }

    public boolean matches(Short value) {
        return Objects.equals(code, value);
    }
}
