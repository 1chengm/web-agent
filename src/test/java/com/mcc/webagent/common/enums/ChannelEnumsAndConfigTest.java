package com.mcc.webagent.common.enums;

import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.config.WebAgentProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * IM 渠道枚举、错误码、Redis 键与默认配置项单元测试。
 *
 * @author web-agent
 * @since 2026-12-05
 */
class ChannelEnumsAndConfigTest {

    @Test
    void shouldParseChannelTypesAndBuildRedisKeys() {
        assertEquals(ChannelTypeEnum.WEB, ChannelTypeEnum.fromCode("web").orElseThrow());
        assertEquals(ChannelTypeEnum.FEISHU, ChannelTypeEnum.fromCode("feishu").orElseThrow());
        assertEquals(ChannelTypeEnum.QQ_BOT, ChannelTypeEnum.fromCode("QQ_BOT").orElseThrow());
        assertEquals(ChannelTypeEnum.TELEGRAM, ChannelTypeEnum.fromCode("telegram").orElseThrow());
        assertFalse(ChannelTypeEnum.WEB.isImChannel());
        assertTrue(ChannelTypeEnum.FEISHU.isImChannel());
        assertTrue(ChannelTypeEnum.QQ_BOT.isImChannel());
        assertTrue(ChannelTypeEnum.TELEGRAM.isImChannel());
        assertTrue(ChannelTypeEnum.fromCode("unknown").isEmpty());

        assertEquals(ChannelChatScopeEnum.DM, ChannelChatScopeEnum.fromCode("dm").orElseThrow());
        assertEquals(ChannelChatScopeEnum.GROUP, ChannelChatScopeEnum.fromCode("group").orElseThrow());
        assertEquals(ChannelIdentityScopeEnum.UNIFIED, ChannelIdentityScopeEnum.fromCode("unified").orElseThrow());
        assertEquals(ChannelIdentityScopeEnum.GROUP_MEMBER, ChannelIdentityScopeEnum.fromCode("group_member").orElseThrow());
        assertEquals(9, ChannelCommandActionEnum.values().length);
        assertEquals(ChannelCommandActionEnum.LIST_TASKS, ChannelCommandActionEnum.valueOf("LIST_TASKS"));
        assertEquals(ChannelTaskStatusEnum.OUTLINE_DRAFT, ChannelTaskStatusEnum.fromCode("OUTLINE_DRAFT").orElseThrow());
        assertEquals(ChannelTaskStatusEnum.PUBLISHED, ChannelTaskStatusEnum.fromCode("published").orElseThrow());
        assertEquals(ChannelIntentActionEnum.CONTINUE_TASK, ChannelIntentActionEnum.fromCode("continue_task").orElseThrow());
        assertEquals(ChannelIntentActionEnum.CLARIFY, ChannelIntentActionEnum.fromCode("CLARIFY").orElseThrow());
        assertEquals("router", ModelSlotEnum.ROUTER.getCode());

        assertEquals(20018, ErrorCodeEnum.CHANNEL_UNSUPPORTED.getCode());
        assertEquals(20019, ErrorCodeEnum.CHANNEL_BIND_CODE_INVALID.getCode());
        assertEquals(40005, ErrorCodeEnum.ARTIFACT_DOWNLOAD_SIGN_INVALID.getCode());

        assertEquals("channel:bind:code:482910", RedisKeyConstant.buildChannelBindCodeKey("482910"));
        assertEquals("channel:bind:fail:feishu:ou_1", RedisKeyConstant.buildChannelBindFailKey("feishu", "ou_1"));
        assertEquals("channel:dedup:feishu:ev1", RedisKeyConstant.buildChannelEventDedupKey("feishu", "ev1"));
        assertEquals("channel:chat:lock:qq_bot:app1:group:g1",
                RedisKeyConstant.buildChannelChatLockKey("qq_bot", "app1", "group", "g1"));
        assertEquals("channel:token:qq_bot:app1", RedisKeyConstant.buildChannelAccessTokenKey("qq_bot", "app1"));
        assertEquals("channel:qq:msgseq:m1", RedisKeyConstant.buildQqMsgSeqKey("m1"));
        assertEquals("channel:group:chat:2026120516:qq_bot:g1",
                RedisKeyConstant.buildChannelGroupChatLimitKey("2026120516", "qq_bot", "g1"));
        assertEquals("channel:group:ppt:2026120516:qq_bot:g1",
                RedisKeyConstant.buildChannelGroupPptLimitKey("2026120516", "qq_bot", "g1"));
        assertEquals("channel:group:web:2026120516:qq_bot:g1",
                RedisKeyConstant.buildChannelGroupWebLimitKey("2026120516", "qq_bot", "g1"));
        assertEquals("channel:clarify:qq_bot:app1:group:g1:u1",
                RedisKeyConstant.buildChannelClarifyKey("qq_bot", "app1", "group", "g1", "u1"));
        assertEquals("channel:trunk:pending:99",
                RedisKeyConstant.buildChannelTrunkPendingNotesKey(99L));

        WebAgentProperties props = new WebAgentProperties();
        assertEquals("https://www.epsilon.beauty", props.getChannel().getPublicBaseUrl());
        assertEquals(300, props.getChannel().getBindCodeTtlSeconds());
        assertEquals(5, props.getChannel().getBindMaxFailAttempts());
        assertEquals(600, props.getChannel().getBindFailCooldownSeconds());
        assertEquals(86400, props.getChannel().getEventDedupTtlSeconds());
        assertEquals(30, props.getChannel().getChatLockTtlSeconds());
        assertEquals(86400L, props.getChannel().getDownloadSignTtlSeconds());
        assertNull(props.getChannel().getGroupBotUserId());
        assertTrue(props.getChannel().isAllowUnboundGroupChat());
        assertEquals(60, props.getChannel().getGroupHourlyChatLimit());
        assertEquals(5, props.getChannel().getGroupHourlyPptLimit());
        assertEquals(3, props.getChannel().getGroupHourlyWebLimit());
        assertFalse(props.getChannel().getFeishu().isEnabled());
        assertFalse(props.getChannel().getQqBot().isEnabled());

        assertTrue(props.getChannel().getRouter().isEnabled());
        assertEquals("router", props.getChannel().getRouter().getModelSlot());
        assertEquals(5, props.getChannel().getRouter().getTimeoutSeconds());
        assertEquals(10, props.getChannel().getRouter().getTrunkInlineMessages());
        assertEquals(3000, props.getChannel().getRouter().getTrunkInlineMaxChars());
        assertEquals(4, props.getChannel().getRouter().getDeltaMaxMessages());
        assertEquals(1200, props.getChannel().getRouter().getDeltaMaxChars());
        assertEquals(5, props.getChannel().getRouter().getMaxRecentTasks());
        assertEquals(120, props.getChannel().getRouter().getClarifyTtlSeconds());
        assertEquals(15, props.getChannel().getRouter().getOutlineStickyMinutes());
    }
}
