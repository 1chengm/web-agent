package com.mcc.webagent.model.request;

import com.mcc.webagent.model.dto.PptOutlineDTO;
import lombok.Data;

/**
 * 画布手工修改大纲请求体。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
public class UpdatePptOutlineRequest {

    private Integer revision;

    private String title;

    private String themeId;

    private PptOutlineDTO outline;
}
