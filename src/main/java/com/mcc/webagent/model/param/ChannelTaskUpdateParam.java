package com.mcc.webagent.model.param;

import com.mcc.webagent.common.enums.ChannelTaskEventTypeEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 局部更新 IM 窗口任务卡状态、摘要、公开链接、主干水位、归档标志或追加里程碑事件的参数对象（仅非空字段参与更新）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelTaskUpdateParam {

    private Long taskId;

    /**
     * 批量窗口定位条件（用于按窗口归档等场景，与 {@code taskId} 共同收敛至统一 UpdateWrapper）。
     */
    private ChannelTaskWindowParam matchWindow;

    private Boolean matchArchived;

    private String matchStatus;

    /**
     * 当调用方未持有 {@code ChannelTaskPO} 时，用于按分支会话 ID 反查任务卡（里程碑回填复用）。
     */
    private Long conversationId;

    private String status;

    private String title;

    private String latestSummary;

    private String publicUrl;

    private Long lastTrunkMsgId;

    private Boolean archived;

    /**
     * 可选控制面里程碑事件类型（用于 {@code recordMilestone} 同步落盘事件，不造独立 MilestoneParam）。
     */
    private ChannelTaskEventTypeEnum eventType;
}
