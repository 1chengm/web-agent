package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Agent 对话式切换视觉主题业务参数对象。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PptAgentThemeSwitchParam {

    /**
     * 所属用户 ID。
     */
    private Long userId;

    /**
     * 目标会话 ID。
     */
    private Long conversationId;

    /**
     * 目标视觉主题 ID。
     */
    private String themeId;
}
