package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 局部更新 IM 窗口任务卡状态、摘要、公开链接、主干水位或归档标志的参数对象（仅非空字段参与更新）。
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

    private String status;

    private String title;

    private String latestSummary;

    private String publicUrl;

    private Long lastTrunkMsgId;

    private Boolean archived;
}
