package com.mcc.webagent.model.param;

import com.mcc.webagent.model.dto.PptOutlineDTO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 画布手工编辑大纲业务参数对象。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PptCanvasOutlineUpdateParam {

    /**
     * 所属用户 ID。
     */
    private Long userId;

    /**
     * 目标演示文稿 ID。
     */
    private Long deckId;

    /**
     * 乐观锁版本号（可选）。
     */
    private Integer revision;

    /**
     * 更新后的演示文稿标题（可选）。
     */
    private String title;

    /**
     * 更新后的视觉主题 ID（可选）。
     */
    private String themeId;

    /**
     * 结构化大纲内容。
     */
    private PptOutlineDTO outline;
}
