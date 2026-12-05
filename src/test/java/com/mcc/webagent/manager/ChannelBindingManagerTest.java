package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelIdentityScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.mapper.ChannelConversationBindingMapper;
import com.mcc.webagent.mapper.ChannelUserIdentityMapper;
import com.mcc.webagent.model.dto.ConversationDTO;
import com.mcc.webagent.model.param.ChannelBindUpsertParam;
import com.mcc.webagent.model.param.ChannelChatBindingParam;
import com.mcc.webagent.model.param.ChannelIdentityQueryParam;
import com.mcc.webagent.model.po.ChannelConversationBindingPO;
import com.mcc.webagent.model.po.ChannelUserIdentityPO;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ChannelBindingManager} 单元测试：覆盖 QQ 群身份回退 DM、飞书统一身份、逻辑删除刷时间戳、
 * 会话指针 upsert/清空及换绑/解绑物理删除 DM 指针。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@ExtendWith(MockitoExtension.class)
class ChannelBindingManagerTest {

    @Mock
    private ChannelUserIdentityMapper identityMapper;

    @Mock
    private ChannelConversationBindingMapper chatBindingMapper;

    @InjectMocks
    private ChannelBindingManager manager;

    @BeforeAll
    static void initMybatisPlusLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, ChannelUserIdentityPO.class);
        TableInfoHelper.initTableInfo(assistant, ChannelConversationBindingPO.class);
    }

    @Test
    void shouldResolveQqGroupIdentityFallingBackToDmScope() {
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(101L);
        dmIdentity.setChannelType(ChannelTypeEnum.QQ_BOT.getCode());
        dmIdentity.setIdentityScope(ChannelIdentityScopeEnum.DM.getCode());
        dmIdentity.setExternalUserId("openid-same");

        when(identityMapper.selectOne(any())).thenReturn(null, dmIdentity);

        ChannelUserIdentityPO found = manager.findActiveIdentityForGroup(
                ChannelIdentityQueryParam.builder()
                        .channelType(ChannelTypeEnum.QQ_BOT.getCode())
                        .appId("app1")
                        .externalGroupId("grp1")
                        .externalUserId("openid-same")
                        .build());

        assertNotNull(found);
        assertEquals(101L, found.getUserId());
        verify(identityMapper, times(2)).selectOne(any());
    }

    @Test
    void shouldResolveFeishuGroupIdentityDirectlyWithUnifiedScope() {
        ChannelUserIdentityPO unified = new ChannelUserIdentityPO();
        unified.setUserId(202L);
        unified.setChannelType(ChannelTypeEnum.FEISHU.getCode());
        unified.setIdentityScope(ChannelIdentityScopeEnum.UNIFIED.getCode());
        unified.setExternalUserId("ou_feishu_1");

        when(identityMapper.selectOne(any())).thenReturn(unified);

        ChannelUserIdentityPO found = manager.findActiveIdentityForGroup(
                ChannelIdentityQueryParam.builder()
                        .channelType(ChannelTypeEnum.FEISHU.getCode())
                        .appId("cli_1")
                        .externalGroupId("oc_grp_1")
                        .externalUserId("ou_feishu_1")
                        .build());

        assertNotNull(found);
        assertEquals(202L, found.getUserId());
        verify(identityMapper, times(1)).selectOne(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldSoftDeleteIdentityWithExplicitUpdatedAtAndDeleteDmChatBindingRow() {
        manager.deleteIdentity(55L);
        ArgumentCaptor<LambdaUpdateWrapper<ChannelUserIdentityPO>> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(identityMapper).update(isNull(), updateCaptor.capture());
        String sqlSet = updateCaptor.getValue().getSqlSet();
        assertNotNull(sqlSet);
        assertTrue(sqlSet.contains("delete_flag"));
        assertTrue(sqlSet.contains("updated_at"));

        manager.deleteDmChatBinding(ChannelChatBindingParam.forDm(
                ChannelTypeEnum.QQ_BOT.getCode(), "app1", "u_openid_1"));
        verify(chatBindingMapper).delete(any());
    }

    @Test
    void shouldInsertIdentityAndUpsertChatBindingAndResolveConversationHelpers() {
        ChannelUserIdentityPO inserted = manager.insertIdentity(ChannelBindUpsertParam.builder()
                .userId(77L)
                .channelType(ChannelTypeEnum.FEISHU.getCode())
                .appId("cli_1")
                .identityScope(ChannelIdentityScopeEnum.UNIFIED.getCode())
                .externalUserId("ou_77")
                .externalNickname("Alice")
                .build());
        assertEquals("", inserted.getExternalGroupId());
        assertNotNull(inserted.getCreatedAt());
        assertNotNull(inserted.getUpdatedAt());
        verify(identityMapper).insert(any(ChannelUserIdentityPO.class));

        ChannelConversationBindingPO existing = new ChannelConversationBindingPO();
        existing.setId(9L);
        existing.setOwnerUserId(10L);
        existing.setActiveConversationId(100L);
        when(chatBindingMapper.selectOne(any())).thenReturn(existing);

        ChannelConversationBindingPO updated = manager.upsertChatBinding(ChannelChatBindingParam.builder()
                .channelType(ChannelTypeEnum.FEISHU.getCode())
                .appId("cli_1")
                .chatScope(ChannelChatScopeEnum.DM.getCode())
                .externalChatId("ou_77")
                .ownerUserId(77L)
                .activeConversationId(200L)
                .build());
        assertEquals(77L, updated.getOwnerUserId());
        assertEquals(200L, updated.getActiveConversationId());
        verify(chatBindingMapper).update(isNull(), any(LambdaUpdateWrapper.class));

        ConversationDTO groupConv = new ConversationDTO();
        groupConv.setUserId(900L);
        groupConv.setSourceChannel(ChannelTypeEnum.QQ_BOT.getCode());
        groupConv.setSourceScope(ChannelChatScopeEnum.GROUP.getCode());
        groupConv.setAgentUserKey("group:qq_bot:grp1");
        assertTrue(groupConv.isGroupScope());
        assertEquals("group:qq_bot:grp1", groupConv.resolveAgentUserKey());
        assertEquals(ChannelTypeEnum.QQ_BOT, groupConv.resolveSourceChannel());

        ConversationDTO webConv = new ConversationDTO();
        webConv.setUserId(7L);
        assertFalse(webConv.isGroupScope());
        assertEquals("7", webConv.resolveAgentUserKey());
        assertEquals(ChannelTypeEnum.WEB, webConv.resolveSourceChannel());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldUpsertAndClearTrunkConversationPointerKeepingActiveCompat() {
        when(chatBindingMapper.selectOne(any())).thenReturn(null);
        ChannelConversationBindingPO created = manager.upsertTrunkBinding(ChannelChatBindingParam.builder()
                .channelType(ChannelTypeEnum.QQ_BOT.getCode())
                .appId("app1")
                .chatScope(ChannelChatScopeEnum.GROUP.getCode())
                .externalChatId("grp9")
                .ownerUserId(900L)
                .trunkConversationId(301L)
                .build());
        assertEquals(301L, created.getTrunkConversationId());
        assertEquals(301L, created.getActiveConversationId());
        verify(chatBindingMapper).insert(any(ChannelConversationBindingPO.class));

        manager.clearTrunkConversation(88L);
        ArgumentCaptor<LambdaUpdateWrapper<ChannelConversationBindingPO>> captor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(chatBindingMapper).update(isNull(), captor.capture());
        String sqlSet = captor.getValue().getSqlSet();
        assertNotNull(sqlSet);
        assertTrue(sqlSet.contains("trunk_conversation_id"));
        assertTrue(sqlSet.contains("active_conversation_id"));
        assertTrue(sqlSet.contains("updated_at"));
    }
}
