package com.mcc.webagent.agent.sandbox;

import com.mcc.webagent.cache.CacheService;
import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.common.enums.LuaScriptTypeEnum;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SandboxSlotQuota} 单元测试：验证基于单一 Redis Hash 的槽位抢占、超限快速拒绝与关闭释放。
 *
 * @author web-agent
 * @since 2026-12-22
 */
class SandboxSlotQuotaTest {

    @Test
    void acquiresSlotAndReleasesFieldOnClose() {
        CacheService cache = mock(CacheService.class);
        when(cache.execute(eq(LuaScriptTypeEnum.ACQUIRE_SANDBOX_SLOT), eq(List.of(RedisKeyConstant.SANDBOX_SLOTS_KEY)),
                any(), any(), any(), any(), any(), any())).thenReturn(1L);

        SandboxSlotQuota quota = new SandboxSlotQuota(cache);
        try (SandboxSlotQuota.SlotHandle ignored = quota.acquire("agentrun", 10)) {
            assertThat(ignored).isNotNull();
        }

        ArgumentCaptor<String> fieldCaptor = ArgumentCaptor.forClass(String.class);
        verify(cache).hDelete(eq(RedisKeyConstant.SANDBOX_SLOTS_KEY), fieldCaptor.capture());
        assertThat(fieldCaptor.getValue()).startsWith("agentrun:");
    }

    @Test
    void rejectsImmediatelyWhenQuotaExhausted() {
        CacheService cache = mock(CacheService.class);
        when(cache.execute(eq(LuaScriptTypeEnum.ACQUIRE_SANDBOX_SLOT), eq(List.of(RedisKeyConstant.SANDBOX_SLOTS_KEY)),
                any(), any(), any(), any(), any(), any())).thenReturn(0L);

        SandboxSlotQuota quota = new SandboxSlotQuota(cache);
        assertThatThrownBy(() -> quota.acquire("docker", 2))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("docker 并发上限 2");
    }
}
