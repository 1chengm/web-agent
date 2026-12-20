package com.mcc.webagent.strategy.channel.delivery;

import com.mcc.webagent.agent.event.TurnCompletionResult;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.TurnStatusEnum;
import com.mcc.webagent.common.util.JwtUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ChannelTaskManager;
import com.mcc.webagent.model.dto.ArtifactDownloadDTO;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import com.mcc.webagent.model.dto.ChannelOutboundReplyDTO;
import com.mcc.webagent.model.param.ChannelFileReplyParam;
import com.mcc.webagent.model.param.ChannelTaskUpdateParam;
import com.mcc.webagent.model.po.ChannelTaskPO;
import com.mcc.webagent.service.ArtifactService;
import com.mcc.webagent.strategy.channel.ChannelAdapterStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * {@link TaskDeliveryStrategy} 单元测试：验证单轮纯文件交付、网页预览交付、以及网页+文件多产物同时交付的
 * 飞书直传字节 / QQ 公网签名直链分流、群聊隐藏 {@code /c/{convId}} 边界与任务台账里程碑记录。
 *
 * @author web-agent
 * @since 2026-12-19
 */
class TaskDeliveryStrategyTest {

    private WebAgentProperties properties;
    private JwtUtils jwtUtils;
    private ArtifactService artifactService;
    private ChannelTaskManager channelTaskManager;
    private com.mcc.webagent.service.PublishService publishService;
    private ChannelAdapterStrategy feishu;
    private ChannelAdapterStrategy qq;
    private TaskDeliveryStrategy strategy;

    @BeforeEach
    void setUp() {
        properties = new WebAgentProperties();
        properties.getChannel().setPublicBaseUrl("https://www.epsilon.beauty");
        jwtUtils = new JwtUtils(properties);
        jwtUtils.init();
        artifactService = mock(ArtifactService.class);
        publishService = mock(com.mcc.webagent.service.PublishService.class);
        channelTaskManager = mock(ChannelTaskManager.class);
        doCallRealMethod().when(channelTaskManager).recordMilestone(any(), any());
        feishu = mock(ChannelAdapterStrategy.class);
        when(feishu.channelType()).thenReturn(ChannelTypeEnum.FEISHU);
        qq = mock(ChannelAdapterStrategy.class);
        when(qq.channelType()).thenReturn(ChannelTypeEnum.QQ_BOT);
        com.mcc.webagent.strategy.channel.ChannelAdapterExecutor adapterExecutor =
                new com.mcc.webagent.strategy.channel.ChannelAdapterExecutor(List.of(feishu, qq));
        strategy = new TaskDeliveryStrategy(
                properties, jwtUtils, artifactService, publishService, channelTaskManager, adapterExecutor);
    }

    @Test
    void feishuDmWorkspaceFilesShouldUploadRawBytesAndAppendSignedLinksAndWorkbenchUrl() {
        when(feishu.prefersPublicFileUrl(anyString())).thenReturn(false);

        byte[] csvData = "k,v\n1,2\n".getBytes(StandardCharsets.UTF_8);
        when(artifactService.openPublicSignedDownload(801L))
                .thenReturn(new ArtifactDownloadDTO(801L, "analysis.csv", "text/csv", (long) csvData.length,
                        new ByteArrayInputStream(csvData)));

        ChannelTaskPO task = taskPo(1, 500L);
        TurnCompletionResult result = new TurnCompletionResult(
                500L, 900L, AgentModeEnum.TASK, TurnStatusEnum.DONE, null,
                "分析已完成。", null, null, null, null,
                List.of(new TurnCompletionResult.PublishedWorkspaceFile(801L, "营收分析表", "analysis.csv", "text/csv", (long) csvData.length)));

        strategy.deliver(buildCtx(ChannelTypeEnum.FEISHU, false, task, result));

        ArgumentCaptor<ChannelFileReplyParam> fileCaptor = ArgumentCaptor.forClass(ChannelFileReplyParam.class);
        verify(feishu).sendFileReply(fileCaptor.capture());
        assertEquals("analysis.csv", fileCaptor.getValue().getFilename());
        assertArrayEquals(csvData, fileCaptor.getValue().getFileBytes());

        ArgumentCaptor<ChannelOutboundReplyDTO> textCaptor = ArgumentCaptor.forClass(ChannelOutboundReplyDTO.class);
        verify(feishu).sendTextReply(textCaptor.capture());
        String reply = textCaptor.getValue().getText();
        assertTrue(reply.contains("analysis.csv"));
        assertTrue(reply.contains("/api/artifacts/801/public-download/"));
        assertTrue(reply.contains("https://www.epsilon.beauty/c/500"));

        verify(channelTaskManager).recordMilestone(
                eq(task),
                argThat((ChannelTaskUpdateParam u) ->
                        Long.valueOf(500L).equals(u.getConversationId())
                                && ChannelTaskStatusEnum.READY.getCode().equals(u.getStatus())
                                && u.getLatestSummary() != null && u.getLatestSummary().contains("analysis.csv")
                                && u.getPublicUrl() != null && u.getPublicUrl().contains("/api/artifacts/801/public-download/")
                                && u.getEventType() == ChannelTaskEventTypeEnum.FILES_READY));
    }

    @Test
    void qqGroupSimultaneousWebAppAndWorkspaceFileShouldAutoPublishAndHideWorkbenchLink() {
        when(qq.prefersPublicFileUrl(argThat(u -> u != null && u.startsWith("https://")))).thenReturn(true);
        when(publishService.publish(new com.mcc.webagent.model.param.SiteVersionParam(18L, 77L, null)))
                .thenReturn(new com.mcc.webagent.model.vo.PublishResultVO(77L, 1, "/sites/18/77/"));

        ChannelTaskPO task = taskPo(2, 600L);
        TurnCompletionResult result = new TurnCompletionResult(
                600L, 901L, AgentModeEnum.TASK, TurnStatusEnum.DONE, null,
                "网页和数据报告均已生成。", 77L, 1, null, null,
                List.of(new TurnCompletionResult.PublishedWorkspaceFile(802L, "汇总图", "chart.png", "image/png", 4096L)));

        strategy.deliver(buildCtx(ChannelTypeEnum.QQ_BOT, true, task, result));

        ArgumentCaptor<ChannelFileReplyParam> fileCaptor = ArgumentCaptor.forClass(ChannelFileReplyParam.class);
        verify(qq).sendFileReply(fileCaptor.capture());
        assertEquals("chart.png", fileCaptor.getValue().getFilename());
        assertNull(fileCaptor.getValue().getFileBytes());
        assertTrue(fileCaptor.getValue().getPublicSignedUrl().contains("/api/artifacts/802/public-download/"));
        verifyNoInteractions(artifactService);

        ArgumentCaptor<ChannelOutboundReplyDTO> textCaptor = ArgumentCaptor.forClass(ChannelOutboundReplyDTO.class);
        verify(qq).sendTextReply(textCaptor.capture());
        String reply = textCaptor.getValue().getText();
        assertTrue(reply.contains("chart.png"));
        assertTrue(reply.contains("https://www.epsilon.beauty/sites/18/77/"));
        assertFalse(reply.contains("/c/600"), "群聊禁止下发会 403 的 /c/{convId} 工作台链接");

        verify(channelTaskManager).recordMilestone(
                eq(task),
                argThat((ChannelTaskUpdateParam u) ->
                        Long.valueOf(600L).equals(u.getConversationId())
                                && ChannelTaskStatusEnum.PUBLISHED.getCode().equals(u.getStatus())
                                && u.getLatestSummary() != null && u.getLatestSummary().contains("chart.png")
                                && u.getPublicUrl() != null && u.getPublicUrl().contains("/api/artifacts/802/public-download/")
                                && u.getEventType() == ChannelTaskEventTypeEnum.FILES_READY));
        verify(channelTaskManager).recordMilestone(
                eq(task),
                argThat((ChannelTaskUpdateParam u) ->
                        Long.valueOf(600L).equals(u.getConversationId())
                                && ChannelTaskStatusEnum.PUBLISHED.getCode().equals(u.getStatus())
                                && u.getLatestSummary() != null && u.getLatestSummary().contains("v1")
                                && "https://www.epsilon.beauty/sites/18/77/".equals(u.getPublicUrl())
                                && u.getEventType() == ChannelTaskEventTypeEnum.PUBLISHED));
    }

    private static ChannelTaskPO taskPo(int seq, Long convId) {
        ChannelTaskPO po = new ChannelTaskPO();
        po.setId((long) seq * 10);
        po.setTaskSeq(seq);
        po.setOwnerUserId(18L);
        po.setConversationId(convId);
        po.setMode(AgentModeEnum.TASK.getCode());
        po.setTitle("测试任务");
        return po;
    }

    private static ChannelDeliveryContext buildCtx(
            ChannelTypeEnum channelType,
            boolean group,
            ChannelTaskPO task,
            TurnCompletionResult result) {
        ChannelInboundMessageDTO inbound = ChannelInboundMessageDTO.builder()
                .channelType(channelType)
                .appId("app_1")
                .chatScope(group ? ChannelChatScopeEnum.GROUP : ChannelChatScopeEnum.DM)
                .externalChatId(group ? "grp_1" : "dm_1")
                .externalGroupId(group ? "grp_1" : "")
                .externalUserId("u_1")
                .messageId("msg_1")
                .build();
        return ChannelDeliveryContext.builder()
                .inbound(inbound)
                .group(group)
                .task(task)
                .result(result)
                .build();
    }
}
