package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * 会话详情视图对象，聚合会话元数据、最新画布产物、绑定站点、工作区交付文件列表及活跃轮次信息。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ConversationDetailVO {

    private ConversationVO conversation;
    private LatestArtifactVO latestArtifact;
    private SiteVO site;
    private ActiveTurnVO activeTurn;
    private List<WorkspaceFileArtifactVO> workspaceFiles;
    private SessionTelemetryVO telemetry;

    public ConversationDetailVO(ConversationVO conversation, LatestArtifactVO latestArtifact, SiteVO site) {
        this(conversation, latestArtifact, site, null, Collections.emptyList(), null);
    }

    public ConversationDetailVO(
            ConversationVO conversation, LatestArtifactVO latestArtifact, SiteVO site, ActiveTurnVO activeTurn) {
        this(conversation, latestArtifact, site, activeTurn, Collections.emptyList(), null);
    }

    public ConversationDetailVO(
            ConversationVO conversation,
            LatestArtifactVO latestArtifact,
            SiteVO site,
            ActiveTurnVO activeTurn,
            List<WorkspaceFileArtifactVO> workspaceFiles) {
        this(conversation, latestArtifact, site, activeTurn, workspaceFiles, null);
    }
}
