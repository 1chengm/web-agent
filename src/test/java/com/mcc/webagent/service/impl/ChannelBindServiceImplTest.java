package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.common.enums.ChannelIdentityScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ChannelBindingManager;
import com.mcc.webagent.manager.ChannelTaskManager;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.model.dto.ChannelBindConsumeResultDTO;
import com.mcc.webagent.model.param.ChannelBindByCodeParam;
import com.mcc.webagent.model.param.ChannelBindUpsertParam;
import com.mcc.webagent.model.param.ChannelChatBindingParam;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.po.ChannelUserIdentityPO;
import com.mcc.webagent.model.po.UserPO;
import com.mcc.webagent.model.vo.ChannelBindCodeVO;
import com.mcc.webagent.model.vo.ChannelBindingVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ChannelBindServiceImpl} 单元测试：覆盖 8 位去易混字符绑定码生成、Lua 原子消费与首绑/幂等重绑/双边换绑、
 * 试错冷却频控（TOO_MANY_REQUESTS）、无效码累加失败计数及解绑不触发 OAuth 防锁死。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@ExtendWith(MockitoExtension.class)
class ChannelBindServiceImplTest {

    @Mock
    private ChannelBindingManager channelBindingManager;

    @Mock
    private ChannelTaskManager channelTaskManager;

    @Mock
    private UserAccountManager userAccountManager;

    @Mock
    private ObjectProvider<StringRedisTemplate> redisTemplateProvider;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private WebAgentProperties props;
    private ChannelBindServiceImpl service;

    @BeforeEach
    void setUp() {
        props = new WebAgentProperties();
        service = new ChannelBindServiceImpl(
                channelBindingManager, channelTaskManager, userAccountManager, props, redisTemplateProvider);
        lenient().when(redisTemplateProvider.getIfAvailable()).thenReturn(redisTemplate);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    void shouldGenerate8CharAmbiguityFreeBindCodeWithRetryOnCollision() {
        UserPO user = new UserPO();
        user.setId(42L);
        when(userAccountManager.findActiveUserById(42L)).thenReturn(user);
        when(valueOperations.setIfAbsent(anyString(), eq("42"), eq(Duration.ofSeconds(300))))
                .thenReturn(false, true);

        ChannelBindCodeVO vo = service.generateBindCode(42L);

        assertEquals(8, vo.getCode().length());
        assertEquals(300, vo.getExpiresInSeconds());
        assertEquals("/bind " + vo.getCode(), vo.getCommandHint());
        assertTrue(ChannelBindServiceImpl.isValidBindCodeFormat(vo.getCode()));
        verify(valueOperations, times(2)).setIfAbsent(anyString(), eq("42"), eq(Duration.ofSeconds(300)));
    }

    @Test
    void shouldAtomicallyConsumeBindCodeSwitchAccountAndClearOldDmPointers() {
        String failKey = RedisKeyConstant.buildChannelBindFailKey("feishu", "ou_A");
        when(valueOperations.get(failKey)).thenReturn("2");
        when(redisTemplate.execute(any(), anyList())).thenReturn("202");

        UserPO targetUser = new UserPO();
        targetUser.setId(202L);
        targetUser.setNickname("小李");
        when(userAccountManager.findActiveUserById(202L)).thenReturn(targetUser);

        // 外部身份曾绑定旧账号 101
        ChannelUserIdentityPO prevByExt = new ChannelUserIdentityPO();
        prevByExt.setId(9L);
        prevByExt.setUserId(101L);
        prevByExt.setExternalUserId("ou_A");
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(prevByExt);

        // 目标账号 202 同 scope 下也曾绑定旧外部身份 ou_OLD
        ChannelUserIdentityPO prevByUser = new ChannelUserIdentityPO();
        prevByUser.setId(11L);
        prevByUser.setUserId(202L);
        prevByUser.setExternalUserId("ou_OLD");
        when(channelBindingManager.findActiveIdentityByUserAndScope(eq(202L), any())).thenReturn(prevByUser);

        ChannelUserIdentityPO inserted = new ChannelUserIdentityPO();
        inserted.setId(12L);
        inserted.setUserId(202L);
        when(channelBindingManager.insertIdentity(any())).thenReturn(inserted);

        ChannelBindConsumeResultDTO result = service.bindByCode(ChannelBindByCodeParam.builder()
                .code("a7k9p2m4")
                .channelType(ChannelTypeEnum.FEISHU.getCode())
                .appId("cli_1")
                .identityScope(ChannelIdentityScopeEnum.UNIFIED.getCode())
                .externalGroupId("")
                .externalUserId("ou_A")
                .externalNickname("张三")
                .build());

        assertEquals(202L, result.userId());
        assertEquals("小李", result.nickname());
        assertTrue(result.switchedFromPrevious());
        verify(redisTemplate).delete(failKey);
        verify(channelBindingManager).deleteIdentity(9L);
        verify(channelBindingManager).deleteDmChatBinding(ChannelChatBindingParam.forDm("feishu", "cli_1", "ou_A"));
        verify(channelTaskManager).archiveWindowTasks(ChannelTaskWindowParam.of("feishu", "cli_1", "dm", "ou_A"));
        verify(channelBindingManager).deleteIdentity(11L);
        verify(channelBindingManager).deleteDmChatBinding(ChannelChatBindingParam.forDm("feishu", "cli_1", "ou_OLD"));
        verify(channelTaskManager).archiveWindowTasks(ChannelTaskWindowParam.of("feishu", "cli_1", "dm", "ou_OLD"));
        verify(channelBindingManager).insertIdentity(any(ChannelBindUpsertParam.class));
    }

    @Test
    void shouldHandleIdempotentRebindToSameUserWithoutDeletingIdentity() {
        when(redisTemplate.execute(any(), anyList())).thenReturn("101");

        UserPO user = new UserPO();
        user.setId(101L);
        user.setNickname("Alice");
        when(userAccountManager.findActiveUserById(101L)).thenReturn(user);

        ChannelUserIdentityPO existing = new ChannelUserIdentityPO();
        existing.setId(5L);
        existing.setUserId(101L);
        existing.setExternalUserId("ou_same");
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(existing);

        ChannelBindConsumeResultDTO result = service.bindByCode(ChannelBindByCodeParam.builder()
                .code("A7K9P2M4")
                .channelType("feishu")
                .appId("cli_1")
                .identityScope("unified")
                .externalUserId("ou_same")
                .externalNickname("Alice-New")
                .build());

        assertEquals(101L, result.userId());
        assertFalse(result.switchedFromPrevious());
        verify(channelBindingManager).updateIdentityMetadata(eq(5L), any(ChannelBindUpsertParam.class));
        verify(channelBindingManager, never()).deleteIdentity(any());
        verify(channelBindingManager, never()).insertIdentity(any());
    }

    @Test
    void shouldRejectInvalidOrExpiredBindCodeAndIncrementFailCounterWithCooldown() {
        String failKey = RedisKeyConstant.buildChannelBindFailKey("qq_bot", "u1");
        when(valueOperations.get(failKey)).thenReturn(null);
        when(redisTemplate.execute(any(), anyList())).thenReturn(null);

        BusinessException expiredEx = assertThrows(BusinessException.class, () -> service.bindByCode(
                ChannelBindByCodeParam.builder()
                        .code("B8M4N6Q2")
                        .channelType("qq_bot")
                        .appId("app1")
                        .identityScope("dm")
                        .externalGroupId("")
                        .externalUserId("u1")
                        .build()));
        assertEquals(ErrorCodeEnum.CHANNEL_BIND_CODE_INVALID.getCode(), expiredEx.getCode());
        verify(valueOperations).increment(failKey);
        verify(redisTemplate).expire(failKey, Duration.ofSeconds(600));

        // 含易混字符 0 / O / 1 / I 或长度不足 8 位，直接拦截且不消费 Redis 绑定码
        BusinessException formatEx = assertThrows(BusinessException.class, () -> service.bindByCode(
                ChannelBindByCodeParam.builder()
                        .code("01OI1234")
                        .channelType("qq_bot")
                        .appId("app1")
                        .identityScope("dm")
                        .externalUserId("u1")
                        .build()));
        assertEquals(ErrorCodeEnum.CHANNEL_BIND_CODE_INVALID.getCode(), formatEx.getCode());
        verify(redisTemplate, times(1)).execute(any(), anyList());
        verify(valueOperations, times(2)).increment(failKey);
    }

    @Test
    void shouldBlockBindAttemptWithTooManyRequestsWhenFailLimitReached() {
        String failKey = RedisKeyConstant.buildChannelBindFailKey("feishu", "ou_brute");
        when(valueOperations.get(failKey)).thenReturn("5");

        BusinessException ex = assertThrows(BusinessException.class, () -> service.bindByCode(
                ChannelBindByCodeParam.builder()
                        .code("A7K9P2M4")
                        .channelType("feishu")
                        .appId("cli_1")
                        .identityScope("unified")
                        .externalUserId("ou_brute")
                        .build()));

        assertEquals(ErrorCodeEnum.TOO_MANY_REQUESTS.getCode(), ex.getCode());
        verify(redisTemplate, never()).execute(any(), anyList());
    }

    @Test
    void shouldListBindingsAndUnbindWithoutTriggeringOAuthLockout() {
        // 即使该用户无邮箱、无手机、无 OAuth 绑定，也允许自由解绑 IM 渠道
        UserPO bareUser = new UserPO();
        bareUser.setId(88L);
        bareUser.setEmail(null);
        bareUser.setEmailVerified(false);
        bareUser.setPhone(null);
        bareUser.setPhoneVerified(false);
        when(userAccountManager.findActiveUserById(88L)).thenReturn(bareUser);

        ChannelUserIdentityPO identity = new ChannelUserIdentityPO();
        identity.setId(33L);
        identity.setUserId(88L);
        identity.setChannelType("feishu");
        identity.setAppId("cli_1");
        identity.setIdentityScope("unified");
        identity.setExternalUserId("ou_88");
        identity.setExternalNickname("Bob");
        identity.setCreatedAt(OffsetDateTime.now());

        when(channelBindingManager.listActiveIdentitiesByUserId(88L)).thenReturn(List.of(identity));
        List<ChannelBindingVO> bindings = service.listUserBindings(88L);
        assertEquals(1, bindings.size());
        assertEquals("feishu", bindings.get(0).getChannelType());
        assertEquals("Bob", bindings.get(0).getExternalNickname());

        when(channelBindingManager.findActiveIdentityById(33L, 88L)).thenReturn(identity);
        service.unbindChannel(88L, 33L);

        verify(channelBindingManager).deleteIdentity(33L);
        verify(channelBindingManager).deleteDmChatBinding(ChannelChatBindingParam.forDm("feishu", "cli_1", "ou_88"));
        verify(channelTaskManager).archiveWindowTasks(ChannelTaskWindowParam.of("feishu", "cli_1", "dm", "ou_88"));
    }
}
