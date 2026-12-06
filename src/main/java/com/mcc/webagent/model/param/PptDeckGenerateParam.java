package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * PPT 阶段 2–4（SLIDES -> IMAGES -> RENDER）全量生成 / 断点续做业务参数对象。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PptDeckGenerateParam {

    /**
     * 所属用户 ID。
     */
    private Long userId;

    /**
     * 目标会话 ID。
     */
    private Long conversationId;

    /**
     * 触发本轮生成的轮次 ID。
     */
    private Long turnId;

    /**
     * 可选整体风格、语气或重点补充说明。
     */
    private String instruction;
}
