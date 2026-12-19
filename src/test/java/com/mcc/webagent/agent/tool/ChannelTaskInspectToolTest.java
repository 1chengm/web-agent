package com.mcc.webagent.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.enums.PptDeckStatusEnum;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import com.mcc.webagent.common.enums.PptStageEnum;
import com.mcc.webagent.common.util.JsonUtils;
import com.mcc.webagent.manager.ChannelTaskManager;
import com.mcc.webagent.manager.PptDeckManager;
import com.mcc.webagent.manager.TurnPersistenceManager;
import com.mcc.webagent.manager.ArtifactManager;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.SiteDTO;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.po.ChannelTaskEventPO;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.model.po.ChatMessagePO;
import com.mcc.webagent.model.po.PptDeckPO;
import com.mcc.webagent.model.vo.WorkspaceFileArtifactVO;
import com.mcc.webagent.service.SiteService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.ToolCallParam;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * {@link ChannelTaskInspectTool} 单元测试：覆盖 PPT 详情（配图/兜底页统计）、WebApp 详情、
 * 窗口隔离保护以及缺少 {@link RuntimeContext} 时的安全错误返回。
 *
 * @author web-agent
 * @since 2026-12-06
 */
class ChannelTaskInspectToolTest {

    private ChannelTaskManager channelTaskManager;
    private PptDeckManager pptDeckManager;
    private SiteService siteService;
    private TurnPersistenceManager turnPersistenceManager;
    private ArtifactManager artifactManager;
    private ChannelTaskInspectTool tool;

    @BeforeEach
    void setUp() {
        channelTaskManager = mock(ChannelTaskManager.class);
        pptDeckManager = mock(PptDeckManager.class);
        siteService = mock(SiteService.class);
        turnPersistenceManager = mock(TurnPersistenceManager.class);
        artifactManager = mock(ArtifactManager.class);
        when(artifactManager.listWorkspaceFilesByConversationId(anyLong())).thenReturn(List.of());
        tool = new ChannelTaskInspectTool(
                channelTaskManager,
                pptDeckManager,
                siteService,
                turnPersistenceManager,
                artifactManager);
    }

    @Test
    void inspectsPptTaskWithImageStatsFallbackPagesEventsAndBranchDialogue() throws Exception {
        ChannelTaskWindowParam window = ChannelTaskWindowParam.of("feishu", "cli_1", "dm", "ou_alice");
        ChannelTaskPO task = new ChannelTaskPO();
        task.setId(101L);
        task.setTaskSeq(1);
        task.setMode(AgentModeEnum.PPT.getCode());
        task.setTitle("春季咖啡发布会");
        task.setStatus(ChannelTaskStatusEnum.READY.getCode());
        task.setLatestSummary("已完成 2 页 PPTX 导出（配图 1/2）");
        task.setConversationId(701L);
        task.setUpdatedAt(OffsetDateTime.now());
        when(channelTaskManager.findByWindowAndSeq(window, 1)).thenReturn(task);

        ChannelTaskEventPO ev = new ChannelTaskEventPO();
        ev.setTaskSeq(1);
        ev.setMode(AgentModeEnum.PPT.getCode());
        ev.setEventType(ChannelTaskEventTypeEnum.PPT_READY.getCode());
        ev.setSummary("已完成 2 页 PPTX 导出（配图 1/2）");
        ev.setCreatedAt(OffsetDateTime.now());
        when(channelTaskManager.listRecentTaskEvents(eq(101L), anyInt())).thenReturn(List.of(ev));

        PptBlockDTO readyImg = new PptBlockDTO();
        readyImg.setType("image");
        readyImg.setImageUrl("https://img.example.com/p1.png");
        PptBlockDTO missingImg = new PptBlockDTO();
        missingImg.setType("image");
        missingImg.setImageUrl("");

        PptSlideDTO s1 = new PptSlideDTO();
        s1.setPageIndex(1);
        s1.setTitle("封面");
        s1.setStatus(PptSlideStatusEnum.READY.getCode());
        s1.setBlocks(List.of(readyImg));

        PptSlideDTO s2 = new PptSlideDTO();
        s2.setPageIndex(2);
        s2.setTitle("市场洞察");
        s2.setStatus(PptSlideStatusEnum.FALLBACK.getCode());
        s2.setBlocks(List.of(missingImg));

        PptDeckPO deck = new PptDeckPO();
        deck.setTitle("春季咖啡发布会");
        deck.setThemeId("editorial");
        deck.setStatus(PptDeckStatusEnum.READY.getCode());
        deck.setStage(PptStageEnum.RENDER.getCode());
        deck.setRevision(3);
        deck.setSlidesJson(List.of(s1, s2));
        when(pptDeckManager.findByConversationId(701L)).thenReturn(deck);

        ChatMessagePO msg = new ChatMessagePO();
        msg.setRole("user");
        msg.setTextPreview("把第 2 页配图重新生成一下");
        when(turnPersistenceManager.listRecentMessages(eq(701L), anyInt())).thenReturn(List.of(msg));

        RuntimeContext rc = RuntimeContext.builder().userId("18").sessionId("chat-500").build();
        rc.put(ChannelTaskWindowParam.class, window);
        ToolCallParam param = ToolCallParam.builder()
                .input(Map.of("taskSeq", 1))
                .runtimeContext(rc)
                .build();

        ToolResultBlock result = tool.inspectSync(param);
        String text = extractText(result);
        JsonNode root = JsonUtils.readTree(text);

        assertEquals(1, root.get("taskSeq").asInt());
        assertEquals("READY", root.get("status").asText());
        assertTrue(root.get("recentEvents").asText().contains("#1(PPT) PPT就绪：已完成 2 页 PPTX 导出（配图 1/2）"));
        assertTrue(root.get("recentBranchMessages").asText().contains("把第 2 页配图重新生成一下"));

        JsonNode pptDetail = root.get("pptDetail");
        assertNotNull(pptDetail);
        assertEquals("editorial", pptDetail.get("themeId").asText());
        assertEquals(2, pptDetail.get("slideCount").asInt());
        assertEquals(1, pptDetail.get("readySlideCount").asInt());
        assertEquals(2, pptDetail.get("fallbackPages").get(0).asInt());
        assertEquals(2, pptDetail.get("imageTotal").asInt());
        assertEquals(1, pptDetail.get("imageReady").asInt());
        assertEquals(2, pptDetail.get("missingImagePages").get(0).asInt());
    }

    @Test
    void inspectsWebAppTaskWithSiteVersionDetails() throws Exception {
        ChannelTaskWindowParam window = ChannelTaskWindowParam.of("qq_bot", "app1", "group", "grp9");
        ChannelTaskPO task = new ChannelTaskPO();
        task.setId(202L);
        task.setTaskSeq(2);
        task.setMode(AgentModeEnum.TASK.getCode());
        task.setTitle("咖啡报名页");
        task.setStatus(ChannelTaskStatusEnum.PUBLISHED.getCode());
        task.setPublicUrl("https://www.epsilon.beauty/sites/900/55/");
        task.setConversationId(702L);
        when(channelTaskManager.findByWindowAndSeq(window, 2)).thenReturn(task);
        when(channelTaskManager.listRecentTaskEvents(eq(202L), anyInt())).thenReturn(List.of());
        when(turnPersistenceManager.listRecentMessages(eq(702L), anyInt())).thenReturn(List.of());

        SiteDTO site = new SiteDTO();
        site.setId(55L);
        site.setTitle("咖啡报名页");
        site.setStatus("PUBLISHED");
        site.setPreviewVersion(2);
        site.setCurrentVersion(2);
        when(siteService.findByConversationId(702L)).thenReturn(site);
        when(artifactManager.listWorkspaceFilesByConversationId(702L)).thenReturn(List.of(
                WorkspaceFileArtifactVO.builder()
                        .artifactId(801L)
                        .filename("summary.csv")
                        .title("营收汇总表")
                        .sizeBytes(1024L)
                        .previewMode("table")
                        .build()));

        RuntimeContext rc = RuntimeContext.builder().userId("18").sessionId("chat-500").build();
        rc.put(ChannelTaskWindowParam.class, window);
        ToolResultBlock result = tool.inspectSync(ToolCallParam.builder()
                .input(Map.of("taskSeq", "#2"))
                .runtimeContext(rc)
                .build());

        JsonNode root = JsonUtils.readTree(extractText(result));
        assertEquals(2, root.get("taskSeq").asInt());
        assertEquals("https://www.epsilon.beauty/sites/900/55/", root.get("publicUrl").asText());
        assertEquals(55L, root.get("webAppDetail").get("siteId").asLong());
        assertEquals(2, root.get("webAppDetail").get("previewVersion").asInt());
        assertEquals(2, root.get("webAppDetail").get("currentVersion").asInt());
        assertEquals("summary.csv", root.get("workspaceFiles").get(0).get("filename").asText());
    }

    @Test
    void rejectsMissingWindowInvalidSeqAndOutOfWindowTask() {
        // 1. 缺少 IM 窗口上下文
        ToolResultBlock noWindow = tool.inspectSync(ToolCallParam.builder()
                .input(Map.of("taskSeq", 1))
                .runtimeContext(RuntimeContext.builder().userId("18").sessionId("chat-500").build())
                .build());
        assertTrue(extractText(noWindow).contains("不在 IM 窗口上下文中"));
        verifyNoInteractions(channelTaskManager);

        // 2. 非法 taskSeq
        ChannelTaskWindowParam window = ChannelTaskWindowParam.of("feishu", "cli_1", "dm", "ou_alice");
        RuntimeContext rc = RuntimeContext.builder().userId("18").sessionId("chat-500").build();
        rc.put(ChannelTaskWindowParam.class, window);
        ToolResultBlock badSeq = tool.inspectSync(ToolCallParam.builder()
                .input(Map.of("taskSeq", 0))
                .runtimeContext(rc)
                .build());
        assertTrue(extractText(badSeq).contains("大于 0"));

        // 3. 当前窗口不存在该任务（严格窗口隔离）
        when(channelTaskManager.findByWindowAndSeq(window, 9)).thenReturn(null);
        ToolResultBlock notFound = tool.inspectSync(ToolCallParam.builder()
                .input(Map.of("taskSeq", 9))
                .runtimeContext(rc)
                .build());
        assertTrue(extractText(notFound).contains("未找到未归档的任务 #9"));
    }

    private static String extractText(ToolResultBlock block) {
        assertNotNull(block);
        assertFalse(block.getOutput().isEmpty());
        return ((TextBlock) block.getOutput().get(0)).getText();
    }
}
