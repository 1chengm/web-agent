package com.mcc.webagent.channel.util;

import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.model.po.ChannelTaskEventPO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ChannelContextFormatter} 单元测试：覆盖主干 Inline 上下文格式化与截断优先级、
 * Delta 增量格式化及 Router/用户双视图任务账本渲染。
 *
 * @author web-agent
 * @since 2026-12-05
 */
class ChannelContextFormatterTest {

    @Test
    void formatRecentTrunkContextPreservesSpeakerLabelsInChronologicalOrderAndPrioritizesNewestOnTruncation() {
        ChatMessagePO m1 = userMessageWithSender(1L, "产品Alice", "很早以前聊过的一段非常长的背景资料：" + "甲".repeat(80));
        ChatMessagePO m2 = assistantMessage(2L, "好的，已了解背景。");
        ChatMessagePO m3 = userMessageWithSender(3L, "市场Bob", "我们下周举办云南手冲咖啡发布会，主题定为米白雅致。");

        String full = ChannelContextFormatter.formatRecentTrunkContext(List.of(m1, m2, m3), 3000);
        assertTrue(full.startsWith("<channel_recent_context>\n"));
        assertTrue(full.endsWith("\n</channel_recent_context>\n\n"));
        assertTrue(full.contains("[发言人: 产品Alice]"));
        assertTrue(full.contains("[发言人: 市场Bob] 我们下周举办云南手冲咖啡发布会，主题定为米白雅致。"));
        assertTrue(full.indexOf("产品Alice") < full.indexOf("市场Bob"));

        // 预算紧凑时优先保留最新消息并严格不超过 maxChars
        int tightBudget = 120;
        String truncated = ChannelContextFormatter.formatRecentTrunkContext(List.of(m1, m2, m3), tightBudget);
        assertTrue(truncated.length() <= tightBudget, "actual length=" + truncated.length());
        assertTrue(truncated.contains("市场Bob"));
        assertFalse(truncated.contains("甲".repeat(30)));
    }

    @Test
    void formatRecentTrunkDeltaReturnsEmptyWhenNoDeltaAndWrapsWhenPresent() {
        assertEquals("", ChannelContextFormatter.formatRecentTrunkDelta(Collections.emptyList(), 1200));
        assertEquals("", ChannelContextFormatter.formatRecentTrunkDelta(null, 1200));

        ChatMessagePO delta = userMessageWithSender(10L, "设计Carol", "顺便把按钮主色改成暖橙色。");
        String formatted = ChannelContextFormatter.formatRecentTrunkDelta(List.of(delta), 1200);
        assertTrue(formatted.startsWith("<recent_trunk_delta>\n"));
        assertTrue(formatted.endsWith("\n</recent_trunk_delta>\n\n"));
        assertTrue(formatted.contains("[发言人: 设计Carol] 顺便把按钮主色改成暖橙色。"));
    }

    @Test
    void formatTaskLedgerForRouterAndUserShouldRenderCompactAndReadableViews() {
        ChannelTaskPO pptTask = new ChannelTaskPO();
        pptTask.setTaskSeq(1);
        pptTask.setMode(AgentModeEnum.PPT.getCode());
        pptTask.setTitle("咖啡品牌发布会");
        pptTask.setStatus(ChannelTaskStatusEnum.READY.getCode());
        pptTask.setCreatorLabel("产品Alice");
        pptTask.setLatestSummary("已导出 10 页 PPTX");

        ChannelTaskPO webTask = new ChannelTaskPO();
        webTask.setTaskSeq(2);
        webTask.setMode(AgentModeEnum.WEB_APP.getCode());
        webTask.setTitle("咖啡活动报名页");
        webTask.setStatus(ChannelTaskStatusEnum.PUBLISHED.getCode());
        webTask.setPublicUrl("https://www.epsilon.beauty/sites/900/15/");

        String routerView = ChannelContextFormatter.formatTaskLedgerForRouter(List.of(pptTask, webTask));
        assertTrue(routerView.contains("#1 | PPT | 咖啡品牌发布会 | READY"));
        assertTrue(routerView.contains("#2 | WEB_APP | 咖啡活动报名页 | PUBLISHED"));
        assertTrue(routerView.contains("https://www.epsilon.beauty/sites/900/15/"));

        String userView = ChannelContextFormatter.formatTaskListForUser(List.of(pptTask, webTask));
        assertTrue(userView.contains("/publish #编号 发布"));
        assertTrue(userView.contains("#1 [PPT] 咖啡品牌发布会 · 已完成"));
        assertTrue(userView.contains("#2 [网页应用] 咖啡活动报名页 · 已发布"));
        assertTrue(userView.contains("公开链接：https://www.epsilon.beauty/sites/900/15/"));

        assertEquals("", ChannelContextFormatter.formatTaskLedgerForRouter(Collections.emptyList()));
        assertTrue(ChannelContextFormatter.formatTaskListForUser(Collections.emptyList()).contains("暂无活跃任务"));

        // 主干 <recent_channel_tasks> 注入包装与归档任务过滤
        ChannelTaskPO archivedTask = new ChannelTaskPO();
        archivedTask.setTaskSeq(3);
        archivedTask.setMode(AgentModeEnum.PPT.getCode());
        archivedTask.setTitle("已归档旧任务");
        archivedTask.setStatus(ChannelTaskStatusEnum.READY.getCode());
        archivedTask.setArchived(Boolean.TRUE);

        String trunkTasks = ChannelContextFormatter.formatRecentTasksForTrunk(List.of(pptTask, webTask, archivedTask));
        assertTrue(trunkTasks.startsWith("<recent_channel_tasks>\n"));
        assertTrue(trunkTasks.endsWith("\n</recent_channel_tasks>\n\n"));
        assertTrue(trunkTasks.contains("#1 | PPT | 咖啡品牌发布会 | READY"));
        assertTrue(trunkTasks.contains("#2 | WEB_APP | 咖啡活动报名页 | PUBLISHED"));
        assertFalse(trunkTasks.contains("已归档旧任务"));
        assertEquals("", ChannelContextFormatter.formatRecentTasksForTrunk(Collections.emptyList()));
        assertEquals("", ChannelContextFormatter.formatRecentTasksForTrunk(List.of(archivedTask)));
    }

    @Test
    void formatRecentActivityForTrunkAndRouterPreservesOrderAndTruncatesFromOldest() {
        assertEquals("", ChannelContextFormatter.formatRecentActivityForTrunk(Collections.emptyList(), 1200));
        assertEquals("", ChannelContextFormatter.formatRecentActivityForRouter(null, 800));

        ChannelTaskEventPO e1 = event(1, AgentModeEnum.PPT, ChannelTaskEventTypeEnum.STARTED,
                "Alice", "发起任务：" + "甲".repeat(80), OffsetDateTime.of(2026, 12, 6, 3, 10, 0, 0, ZoneOffset.ofHours(8)));
        ChannelTaskEventPO e2 = event(1, AgentModeEnum.PPT, ChannelTaskEventTypeEnum.CONTINUED,
                "Alice", "收到指令：帮我把第 7 页配图重新生成", OffsetDateTime.of(2026, 12, 6, 3, 15, 0, 0, ZoneOffset.ofHours(8)));
        ChannelTaskEventPO e3 = event(1, AgentModeEnum.PPT, ChannelTaskEventTypeEnum.PPT_READY,
                "", "已完成 20 页 PPTX 导出（配图 10/10）", OffsetDateTime.of(2026, 12, 6, 3, 18, 0, 0, ZoneOffset.ofHours(8)));

        String trunkView = ChannelContextFormatter.formatRecentActivityForTrunk(List.of(e1, e2, e3), 1200);
        assertTrue(trunkView.startsWith("<recent_channel_activity>\n"));
        assertTrue(trunkView.endsWith("\n</recent_channel_activity>\n\n"));
        assertTrue(trunkView.contains("[03:10] #1(PPT) 发起任务[Alice]：发起任务："));
        assertTrue(trunkView.contains("[03:15] #1(PPT) 收到指令[Alice]：收到指令：帮我把第 7 页配图重新生成"));
        assertTrue(trunkView.contains("[03:18] #1(PPT) PPT就绪：已完成 20 页 PPTX 导出（配图 10/10）"));
        assertTrue(trunkView.indexOf("[03:10]") < trunkView.indexOf("[03:15]"));
        assertTrue(trunkView.indexOf("[03:15]") < trunkView.indexOf("[03:18]"));

        // 预算紧凑时优先保留最新活动并严守预算上限
        String tightRouter = ChannelContextFormatter.formatRecentActivityForRouter(List.of(e1, e2, e3), 90);
        assertTrue(tightRouter.length() <= 90, "actual=" + tightRouter.length());
        assertTrue(tightRouter.contains("PPT就绪"));
        assertFalse(tightRouter.contains("甲".repeat(30)));
    }

    private static ChannelTaskEventPO event(
            int seq,
            AgentModeEnum mode,
            ChannelTaskEventTypeEnum type,
            String actor,
            String summary,
            OffsetDateTime createdAt) {
        ChannelTaskEventPO po = new ChannelTaskEventPO();
        po.setTaskSeq(seq);
        po.setMode(mode.getCode());
        po.setEventType(type.getCode());
        po.setActorLabel(actor);
        po.setSummary(summary);
        po.setCreatedAt(createdAt);
        return po;
    }

    private static ChatMessagePO userMessageWithSender(Long id, String speaker, String text) {
        ChatMessagePO msg = new ChatMessagePO();
        msg.setId(id);
        msg.setRole("user");
        msg.setBlocks(List.of(
                Map.of("type", "sender", "label", speaker, "channel", "qq_bot"),
                Map.of("type", "text", "source", "main", "text", text)));
        msg.setTextPreview(text);
        return msg;
    }

    private static ChatMessagePO assistantMessage(Long id, String text) {
        ChatMessagePO msg = new ChatMessagePO();
        msg.setId(id);
        msg.setRole("assistant");
        msg.setBlocks(List.of(Map.of("type", "text", "source", "main", "text", text)));
        msg.setTextPreview(text);
        return msg;
    }
}
