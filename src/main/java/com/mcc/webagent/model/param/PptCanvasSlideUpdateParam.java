package com.mcc.webagent.model.param;

import com.mcc.webagent.model.dto.PptSlideDTO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 画布单页结构化微调业务参数对象。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PptCanvasSlideUpdateParam {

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
     * 目标页码（从 1 开始，可选，未传时回退 {@code slide.pageIndex}）。
     */
    private Integer pageIndex;

    /**
     * 更新后的单页结构数据。
     */
    private PptSlideDTO slide;
}
