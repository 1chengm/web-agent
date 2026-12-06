package com.mcc.webagent.common.enums;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * Redis Lua 脚本清单枚举：统一维护脚本文件名与返回值类型，消除业务层内联 Lua 字符串。
 *
 * @author mcc
 * @since 2026-12-06
 */
@Getter
@AllArgsConstructor
public enum LuaScriptTypeEnum {

    /**
     * 原子读取并删除字符串键（用于一次性 IM 绑定码、OAuth state 等）。
     */
    GET_AND_DELETE("get_and_delete.lua", String.class),

    /**
     * 校验锁令牌一致后原子删除分布式锁。
     */
    RELEASE_LOCK("release_lock.lua", Long.class),

    /**
     * 原子校验邮箱验证码哈希、累加错误次数并在成功/超限时删除。
     */
    VERIFY_AND_CONSUME_CODE("verify_and_consume_code.lua", Long.class);

    private final String scriptName;
    private final Class<?> resultType;
}
