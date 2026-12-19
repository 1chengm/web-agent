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
        assertEquals(11, ChannelRouteActionEnum.values().length);
        assertEquals(ChannelRouteActionEnum.LIST_TASKS, ChannelRouteActionEnum.valueOf("LIST_TASKS"));
        assertEquals(ChannelRouteActionEnum.STOP_TASK, ChannelRouteActionEnum.fromCode("stop_task").orElseThrow());
        assertEquals(ChannelRouteActionEnum.CONTINUE_TASK, ChannelRouteActionEnum.fromCode("continue_task").orElseThrow());
        assertEquals(ChannelRouteActionEnum.CLARIFY, ChannelRouteActionEnum.fromCode("CLARIFY").orElseThrow());
        assertEquals(ChannelTaskStatusEnum.OUTLINE_DRAFT, ChannelTaskStatusEnum.fromCode("OUTLINE_DRAFT").orElseThrow());
        assertEquals(ChannelTaskStatusEnum.PUBLISHED, ChannelTaskStatusEnum.fromCode("published").orElseThrow());
        assertEquals(ChannelTaskStatusEnum.STOPPED, ChannelTaskStatusEnum.fromCode("stopped").orElseThrow());
        assertEquals("router", ModelSlotEnum.ROUTER.getCode());

        assertEquals(20018, ErrorCodeEnum.CHANNEL_UNSUPPORTED.getCode());
        assertEquals(20019, ErrorCodeEnum.CHANNEL_BIND_CODE_INVALID.getCode());
        assertEquals(40005, ErrorCodeEnum.ARTIFACT_DOWNLOAD_SIGN_INVALID.getCode());

        assertEquals("channel:bind:code:482910", RedisKeyConstant.buildChannelBindCodeKey("482910"));
        assertEquals("channel:group:limit:2026120516:qq_bot:g1",
                RedisKeyConstant.buildChannelGroupLimitKey("2026120516", "qq_bot", "g1"));
        assertEquals("sandbox:lock:user:42", RedisKeyConstant.buildUserSandboxLockKey(42L));
        assertEquals(9, RedisKeyConstant.class.getDeclaredFields().length, "RedisKeyConstant 应仅保留 9 个键前缀常量");

        WebAgentProperties props = new WebAgentProperties();
        assertEquals("https://www.epsilon.beauty", props.getChannel().getPublicBaseUrl());
        assertEquals(300, props.getChannel().getBindCodeTtlSeconds());
        assertEquals(86400L, props.getChannel().getDownloadSignTtlSeconds());
        assertNull(props.getChannel().getGroupBotUserId());
        assertTrue(props.getChannel().isAllowUnboundGroupChat());
        assertEquals(60, props.getChannel().getGroupHourlyChatLimit());
        assertEquals(5, props.getChannel().getGroupHourlyPptLimit());
        assertEquals(3, props.getChannel().getGroupHourlyTaskLimit());
        assertFalse(props.getChannel().getFeishu().isEnabled());
        assertFalse(props.getChannel().getQqBot().isEnabled());

        assertTrue(props.getChannel().getRouter().isEnabled());
        assertEquals("router", props.getChannel().getRouter().getModelSlot());
        assertEquals(5, props.getChannel().getRouter().getTimeoutSeconds());
    }
}
