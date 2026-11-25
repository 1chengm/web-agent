package com.mcc.webagent.chat.vo;

import com.mcc.webagent.site.vo.LatestArtifactVO;
import com.mcc.webagent.site.vo.SiteVO;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 会话详情视图对象，聚合会话元数据、最新画布产物及绑定站点信息。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ConversationDetailVO {

    /**
     * 会话基础信息。
     */
    private ConversationVO conversation;

    /**
     * 最新就绪产物摘要（无产物时为 {@code null}）。
     */
    private LatestArtifactVO latestArtifact;

    /**
     * 绑定的站点元数据（{@code chat} 模式下为 {@code null}）。
     */
    private SiteVO site;
}
