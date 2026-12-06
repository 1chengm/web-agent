package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 画布切换视觉主题业务参数对象。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PptCanvasThemeSwitchParam {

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
     * 目标视觉主题 ID。
     */
    private String themeId;
}
