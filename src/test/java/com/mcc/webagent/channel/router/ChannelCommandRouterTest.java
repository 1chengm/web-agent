package com.mcc.webagent.channel.router;

import com.mcc.webagent.common.enums.ChannelCommandActionEnum;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link ChannelCommandRouter} 确定性指令路由、PPT 大纲精确短确认词与统一 {@code #seq} 解析单元测试。
 *
 * @author web-agent
 * @since 2026-12-05
 */
class ChannelCommandRouterTest {

    private final ChannelCommandRouter router = new ChannelCommandRouter();

    @Test
    void shouldParseExplicitCommandsAndExactShortOutlineConfirmations() {
        var bind = router.route("/bind 482910");
        assertEquals(ChannelCommandActionEnum.BIND, bind.action());
        assertEquals("482910", bind.argument());

        var ppt = router.route("/ppt 2026 年度产品复盘");
        assertEquals(ChannelCommandActionEnum.START_PPT, ppt.action());
        assertEquals("2026 年度产品复盘", ppt.argument());

        var web = router.route("/web 做一个咖啡店官网");
        assertEquals(ChannelCommandActionEnum.START_WEB_APP, web.action());
        assertEquals("做一个咖啡店官网", web.argument());

        var webPublish = router.route("/web publish");
        assertEquals(ChannelCommandActionEnum.PUBLISH_WEB_APP, webPublish.action());
        assertEquals("", webPublish.argument());

        var webPublishVer = router.route("/web PUBLISH v2");
        assertEquals(ChannelCommandActionEnum.PUBLISH_WEB_APP, webPublishVer.action());
        assertEquals("v2", webPublishVer.argument());

        var publishAlias = router.route("/publish 3");
        assertEquals(ChannelCommandActionEnum.PUBLISH_WEB_APP, publishAlias.action());
        assertEquals("3", publishAlias.argument());

        assertEquals(ChannelCommandActionEnum.HELP, router.route("帮助").action());
        assertEquals(ChannelCommandActionEnum.NEW_CHAT, router.route("新对话").action());

        // 唯一近期 OUTLINE_DRAFT 状态下匹配精确短确认词
        assertEquals(ChannelCommandActionEnum.CONTINUE_PPT_OUTLINE, router.route("确认", true).action());
        assertEquals(ChannelCommandActionEnum.CONTINUE_PPT_OUTLINE, router.route("确认！", true).action());
        assertEquals(ChannelCommandActionEnum.CONTINUE_PPT_OUTLINE, router.route("开始生成", true).action());
        assertEquals(ChannelCommandActionEnum.CONTINUE_PPT_OUTLINE, router.route("生成", true).action());
        assertEquals(ChannelCommandActionEnum.CONTINUE_PPT_OUTLINE, router.route("OK", true).action());

        // 显式 /new 优先于大纲确认
        assertEquals(ChannelCommandActionEnum.NEW_CHAT, router.route("/new", true).action());
    }

    @Test
    void shouldNotMatchConfirmWithoutOutlineDraftOrPrefixCollision() {
        assertEquals(ChannelCommandActionEnum.CONTINUE_CURRENT, router.route("确认", false).action());
        assertEquals(ChannelCommandActionEnum.CONTINUE_CURRENT, router.route("今天天气真不错", false).action());

        // 防止 /bindabc 误识别为 /bind
        assertEquals(ChannelCommandActionEnum.CONTINUE_CURRENT, router.route("/bindabc 123").action());
    }

    @Test
    void shouldRouteTaskListCommandsAndProvideUnifiedSeqRegexHelpers() {
        assertEquals(ChannelCommandActionEnum.LIST_TASKS, router.route("/tasks").action());
        assertEquals(ChannelCommandActionEnum.LIST_TASKS, router.route("/TASKS").action());
        assertEquals(ChannelCommandActionEnum.LIST_TASKS, router.route("任务列表").action());
        assertEquals(ChannelCommandActionEnum.LIST_TASKS, router.route("近期任务").action());
        assertEquals(ChannelCommandActionEnum.LIST_TASKS, router.route("查看任务").action());

        var pubSeq = router.route("/web publish #2");
        assertEquals(ChannelCommandActionEnum.PUBLISH_WEB_APP, pubSeq.action());
        assertEquals("#2", pubSeq.argument());

        var pubSeqVer = router.route("/web publish #2 v1");
        assertEquals(ChannelCommandActionEnum.PUBLISH_WEB_APP, pubSeqVer.action());
        assertEquals("#2 v1", pubSeqVer.argument());

        var pubShort = router.route("/publish #2");
        assertEquals(ChannelCommandActionEnum.PUBLISH_WEB_APP, pubShort.action());
        assertEquals("#2", pubShort.argument());

        assertEquals(2, ChannelCommandRouter.parseExplicitTaskSeq("#2"));
        assertEquals(2, ChannelCommandRouter.parseExplicitTaskSeq("#2 换成深蓝科技"));
        assertEquals(2, ChannelCommandRouter.parseExplicitTaskSeq("/web publish #2 v1"));
        assertEquals(12, ChannelCommandRouter.parseExplicitTaskSeq("把 ＃12 改成暖橙色"));
        assertNull(ChannelCommandRouter.parseExplicitTaskSeq("#0"));
        assertNull(ChannelCommandRouter.parseExplicitTaskSeq("颜色 #a3f9"));
        assertNull(ChannelCommandRouter.parseExplicitTaskSeq("https://example.com/#2"));
        assertNull(ChannelCommandRouter.parseExplicitTaskSeq("普通文本无编号"));

        assertEquals(2, ChannelCommandRouter.parseLeadingExplicitTaskSeq("#2 换成深蓝科技"));
        assertEquals(2, ChannelCommandRouter.parseLeadingExplicitTaskSeq("#2"));
        assertNull(ChannelCommandRouter.parseLeadingExplicitTaskSeq("请把 #2 换成深蓝科技"));
        assertEquals("换成深蓝科技", ChannelCommandRouter.stripLeadingTaskSeq("#2 换成深蓝科技"));
        assertEquals("", ChannelCommandRouter.stripLeadingTaskSeq("#2"));
        assertEquals("v1", ChannelCommandRouter.stripTaskSeqTokens("#2 v1"));
        assertEquals(2, ChannelCommandRouter.parsePublishVersion("v2"));
        assertEquals(3, ChannelCommandRouter.parsePublishVersion("3"));
        assertNull(ChannelCommandRouter.parsePublishVersion("v0"));
        assertNull(ChannelCommandRouter.parsePublishVersion("abc"));
        assertTrue(ChannelCommandRouter.looksLikePublishRequest("把 #2 发布一下"));
        assertFalse(ChannelCommandRouter.looksLikePublishRequest("#2 换成深蓝科技"));
    }

    @Test
    void shouldDelegateFuzzyChineseAndNewTopicRequestsToSlowPathDuringOutlineDraft() {
        // 模糊中文（新主题、修改大纲长句）不再靠 Fast Path 硬词表拦截，统一交由 ChannelIntentRouter 裁决
        assertEquals(ChannelCommandActionEnum.CONTINUE_CURRENT,
                router.route("再帮我做一份四六级考试指导 PPT", true).action());
        assertEquals(ChannelCommandActionEnum.CONTINUE_CURRENT,
                router.route("帮我新建一个咖啡店网站", true).action());
        assertEquals(ChannelCommandActionEnum.CONTINUE_CURRENT,
                router.route("把第 3 页改成听力技巧", true).action());
        assertEquals(ChannelCommandActionEnum.CONTINUE_CURRENT,
                router.route("换成商务钴蓝主题", true).action());
    }
}
