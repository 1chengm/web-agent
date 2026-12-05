package com.mcc.webagent.channel.router;

import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelCommandActionEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.PptStageEnum;
import com.mcc.webagent.model.dto.ConversationDTO;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link ChannelCommandRouter} 确定性指令路由与 PPT 大纲粘性确认单元测试。
 *
 * @author web-agent
 * @since 2026-12-05
 */
class ChannelCommandRouterTest {

    private final ChannelCommandRouter router = new ChannelCommandRouter();

    @Test
    void shouldParseExplicitCommandsAndPptOutlineConfirmation() {
        var bind = router.route("/bind 482910", null, null, null);
        assertEquals(ChannelCommandActionEnum.BIND, bind.action());
        assertEquals("482910", bind.argument());

        var ppt = router.route("/ppt 2026 年度产品复盘", null, null, null);
        assertEquals(ChannelCommandActionEnum.START_PPT, ppt.action());
        assertEquals("2026 年度产品复盘", ppt.argument());

        var web = router.route("/web 做一个咖啡店官网", null, null, null);
        assertEquals(ChannelCommandActionEnum.START_WEB_APP, web.action());
        assertEquals("做一个咖啡店官网", web.argument());

        var webPublish = router.route("/web publish", null, null, null);
        assertEquals(ChannelCommandActionEnum.PUBLISH_WEB_APP, webPublish.action());
        assertEquals("", webPublish.argument());

        var webPublishVer = router.route("/web PUBLISH v2", null, null, null);
        assertEquals(ChannelCommandActionEnum.PUBLISH_WEB_APP, webPublishVer.action());
        assertEquals("v2", webPublishVer.argument());

        var publishAlias = router.route("/publish 3", null, null, null);
        assertEquals(ChannelCommandActionEnum.PUBLISH_WEB_APP, publishAlias.action());
        assertEquals("3", publishAlias.argument());

        var help = router.route("帮助", null, null, null);
        assertEquals(ChannelCommandActionEnum.HELP, help.action());

        var newChat = router.route("新对话", null, null, null);
        assertEquals(ChannelCommandActionEnum.NEW_CHAT, newChat.action());

        ConversationDTO pptConv = new ConversationDTO();
        pptConv.setId(55L);
        pptConv.setMode(AgentModeEnum.PPT.getCode());
        var confirm = router.route("可以，按这个大纲生成吧", pptConv,
                PptStageEnum.OUTLINE.getCode(), PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
        assertEquals(ChannelCommandActionEnum.CONTINUE_PPT_OUTLINE, confirm.action());

        var editOutline = router.route("把第3页改成竞品对比分析", pptConv,
                PptStageEnum.OUTLINE.getCode(), PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
        assertEquals(ChannelCommandActionEnum.CONTINUE_PPT_OUTLINE, editOutline.action());

        var reset = router.route("/new", pptConv, PptStageEnum.OUTLINE.getCode(), PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
        assertEquals(ChannelCommandActionEnum.NEW_CHAT, reset.action());
    }

    @Test
    void shouldNotMatchReadyPptAsOutlineContinuationOrPrefixCollision() {
        ConversationDTO pptConv = new ConversationDTO();
        pptConv.setId(56L);
        pptConv.setMode(AgentModeEnum.PPT.getCode());

        var afterReady = router.route("今天天气真不错", pptConv,
                PptStageEnum.RENDER.getCode(), PptDeckStatusEnum.READY.getCode());
        assertEquals(ChannelCommandActionEnum.CONTINUE_CURRENT, afterReady.action());

        // 防止 /bindabc 误识别为 /bind
        var nonCmd = router.route("/bindabc 123", null, null, null);
        assertEquals(ChannelCommandActionEnum.CONTINUE_CURRENT, nonCmd.action());
    }

    @Test
    void shouldRouteTaskListCommandsAndPublishWithExplicitTaskSeq() {
        assertEquals(ChannelCommandActionEnum.LIST_TASKS, router.route("/tasks", null, null, null).action());
        assertEquals(ChannelCommandActionEnum.LIST_TASKS, router.route("/TASKS", null, null, null).action());
        assertEquals(ChannelCommandActionEnum.LIST_TASKS, router.route("任务列表", null, null, null).action());
        assertEquals(ChannelCommandActionEnum.LIST_TASKS, router.route("近期任务", null, null, null).action());
        assertEquals(ChannelCommandActionEnum.LIST_TASKS, router.route("查看任务", null, null, null).action());

        var pubSeq = router.route("/web publish #2", null, null, null);
        assertEquals(ChannelCommandActionEnum.PUBLISH_WEB_APP, pubSeq.action());
        assertEquals("#2", pubSeq.argument());

        var pubSeqVer = router.route("/web publish #2 v1", null, null, null);
        assertEquals(ChannelCommandActionEnum.PUBLISH_WEB_APP, pubSeqVer.action());
        assertEquals("#2 v1", pubSeqVer.argument());

        var pubShort = router.route("/publish #2", null, null, null);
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
    }

    @Test
    void shouldNotHijackNewTopicRequestsDuringPptOutlineDraft() {
        ConversationDTO pptConv = new ConversationDTO();
        pptConv.setId(58L);
        pptConv.setMode(AgentModeEnum.PPT.getCode());

        // 新主题守卫：放行返回 CONTINUE_CURRENT 交给 Slow Path Router 判为 START_PPT / START_WEB_APP
        var newPpt = router.route("再帮我做一份四六级考试指导 PPT", pptConv,
                PptStageEnum.OUTLINE.getCode(), PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
        assertEquals(ChannelCommandActionEnum.CONTINUE_CURRENT, newPpt.action());

        var newWeb = router.route("帮我新建一个咖啡店网站", pptConv,
                PptStageEnum.OUTLINE.getCode(), PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
        assertEquals(ChannelCommandActionEnum.CONTINUE_CURRENT, newWeb.action());

        // 合法的确认与大纲修改仍由 Fast Path 0ms 命中 CONTINUE_PPT_OUTLINE
        var confirm = router.route("确认", pptConv,
                PptStageEnum.OUTLINE.getCode(), PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
        assertEquals(ChannelCommandActionEnum.CONTINUE_PPT_OUTLINE, confirm.action());

        var editPage = router.route("把第 3 页改成听力技巧", pptConv,
                PptStageEnum.OUTLINE.getCode(), PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
        assertEquals(ChannelCommandActionEnum.CONTINUE_PPT_OUTLINE, editPage.action());

        var editTheme = router.route("换成商务钴蓝主题", pptConv,
                PptStageEnum.OUTLINE.getCode(), PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
        assertEquals(ChannelCommandActionEnum.CONTINUE_PPT_OUTLINE, editTheme.action());
    }
}
