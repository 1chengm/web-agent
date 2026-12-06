package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * PPT 阶段 1（OUTLINE）大纲生成业务参数对象。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PptOutlineGenerateParam {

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
     * PPT 演示主题与核心需求描述。
     */
    private String topic;

    /**
     * 期望幻灯片页数（可选，未传时由业务层兜底）。
     */
    private Integer slideCount;

    /**
     * 视觉主题 ID（可选，未传时由业务层使用默认主题兜底）。
     */
    private String themeId;

    /**
     * 参考文档附件产物 ID 列表（可选）。
     */
    private List<Long> attachmentIds;
}
