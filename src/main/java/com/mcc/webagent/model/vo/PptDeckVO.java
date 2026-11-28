package com.mcc.webagent.model.vo;

import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * PPT 画布展示视图对象。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
public class PptDeckVO {

    private Long id;

    private Long conversationId;

    private Long artifactId;

    private String title;

    private String themeId;

    private String status;

    private String stage;

    private String errorMsg;

    private Integer revision;

    private PptOutlineDTO outline;

    private List<PptSlideDTO> slides;

    private String downloadUrl;

    private OffsetDateTime updatedAt;
}
