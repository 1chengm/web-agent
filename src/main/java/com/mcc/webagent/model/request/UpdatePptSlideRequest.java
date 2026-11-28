package com.mcc.webagent.model.request;

import com.mcc.webagent.model.dto.PptSlideDTO;
import lombok.Data;

/**
 * 画布单页结构化微调请求体。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
public class UpdatePptSlideRequest {

    private Integer revision;

    private Integer pageIndex;

    private PptSlideDTO slide;
}
