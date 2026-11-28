package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 会话当前进行中的轮次摘要视图对象，用于跨页面退出、刷新或多端切换后自动续传 SSE 流。
 *
 * @author mcc
 * @since 2026-11-29
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ActiveTurnVO {

    /**
     * 活跃轮次主键 ID。
     */
    private Long turnId;

    /**
     * 轮次当前状态（如 {@code RUNNING}、{@code WAITING_APPROVAL}）。
     */
    private String status;
}
