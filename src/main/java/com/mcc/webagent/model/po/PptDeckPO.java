package com.mcc.webagent.model.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.mcc.webagent.config.PgJsonbTypeHandler;
import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptSourceSectionDTO;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * PPT 演示文稿主表 {@code ppt_deck} 数据持久化对象。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
@TableName(value = "ppt_deck", autoResultMap = true)
public class PptDeckPO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long conversationId;

    private Long artifactId;

    private String title;

    private String themeId;

    /**
     * 整体生命周期状态：OUTLINE_DRAFT / RUNNING / PAUSED / READY / FAILED。
     */
    private String status;

    /**
     * 正交阶段：OUTLINE / SLIDES / IMAGES / RENDER。
     */
    private String stage;

    /**
     * 整阶段不可恢复错误说明（正常执行或完成时置 null）。
     */
    private String errorMsg;

    @TableField(typeHandler = PgJsonbTypeHandler.class)
    private PptOutlineDTO outlineJson;

    @TableField(typeHandler = PgJsonbTypeHandler.class)
    private List<PptSlideDTO> slidesJson;

    @TableField(typeHandler = PgJsonbTypeHandler.class)
    private List<PptSourceSectionDTO> sourceSummary;

    private Integer revision;

    private OffsetDateTime createdAt;

    private OffsetDateTime updatedAt;
}
