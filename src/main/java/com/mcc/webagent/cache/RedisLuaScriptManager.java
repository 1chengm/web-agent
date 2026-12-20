package com.mcc.webagent.cache;

import com.mcc.webagent.common.enums.LuaScriptTypeEnum;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Redis Lua 脚本资源加载与缓存管理器：按 {@link LuaScriptTypeEnum} 懒加载并缓存
 * {@code classpath:lua/*.lua} 脚本对象，避免重复 IO 与散落的脚本字符串。
 *
 * @author mcc
 * @since 2026-12-06
 */
@Component
public class RedisLuaScriptManager {

    private static final String LUA_CLASSPATH_PREFIX = "lua/";

    private final Map<LuaScriptTypeEnum, DefaultRedisScript<?>> scriptCache = new ConcurrentHashMap<>();

    /**
     * 按枚举获取已缓存的 {@link DefaultRedisScript}。
     */
    @SuppressWarnings("unchecked")
    public <T> DefaultRedisScript<T> getScript(LuaScriptTypeEnum scriptType) {
        return (DefaultRedisScript<T>) scriptCache.computeIfAbsent(scriptType, type -> {
            DefaultRedisScript<Object> script = new DefaultRedisScript<>();
            script.setLocation(new ClassPathResource(
                    LUA_CLASSPATH_PREFIX + type.getScriptName(),
                    RedisLuaScriptManager.class.getClassLoader()));
            script.setResultType((Class<Object>) type.getResultType());
            return script;
        });
    }
}
