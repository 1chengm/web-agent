package com.mcc.webagent.cache;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.LuaScriptTypeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.manager.UnavailableObjectStorageManager;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link RedisLuaScriptManager}、{@link RedisCacheServiceImpl} 与 {@link UnavailableObjectStorageManager} 单元测试。
 *
 * @author mcc
 * @since 2026-12-06
 */
class RedisCacheAndStorageFallbackTest {

    @Test
    void luaScriptManagerLoadsAndCachesAllRegisteredClasspathScripts() {
        RedisLuaScriptManager manager = new RedisLuaScriptManager();

        for (LuaScriptTypeEnum type : LuaScriptTypeEnum.values()) {
            DefaultRedisScript<?> first = manager.getScript(type);
            DefaultRedisScript<?> second = manager.getScript(type);

            assertThat(first).isSameAs(second);
            assertThat(first.getResultType()).isEqualTo(type.getResultType());
            assertThat(first.getScriptAsString()).isNotBlank();
        }
    }

    @Test
    void cacheServiceDelegatesLuaExecutionViaScriptManager() {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        RedisLuaScriptManager scriptManager = new RedisLuaScriptManager();
        RedisCacheServiceImpl cacheService = new RedisCacheServiceImpl(template, scriptManager);

        DefaultRedisScript<String> expectedScript = scriptManager.getScript(LuaScriptTypeEnum.GET_AND_DELETE);
        when(template.execute(eq(expectedScript), eq(List.of("k:1")))).thenReturn("val-1");

        String result = cacheService.execute(LuaScriptTypeEnum.GET_AND_DELETE, List.of("k:1"));
        assertThat(result).isEqualTo("val-1");
        verify(template).execute(eq(expectedScript), eq(List.of("k:1")));
    }

    @Test
    void unavailableObjectStorageManagerReportsUnavailableAndThrowsStorageUnavailable() {
        UnavailableObjectStorageManager fallback = new UnavailableObjectStorageManager();
        assertThat(fallback.isAvailable()).isFalse();

        assertThatThrownBy(() -> fallback.ensureBucket("b"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.STORAGE_UNAVAILABLE);
        assertThatThrownBy(() -> fallback.getObject("b", "k"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.STORAGE_UNAVAILABLE);
        assertThatThrownBy(() -> fallback.exists("b", "k"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.STORAGE_UNAVAILABLE);
        assertThatThrownBy(() -> fallback.deleteObject("b", "k"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.STORAGE_UNAVAILABLE);
    }
}
