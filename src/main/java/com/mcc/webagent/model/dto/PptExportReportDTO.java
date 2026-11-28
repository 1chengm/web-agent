package com.mcc.webagent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * PPTX 渲染回读校验报告。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class PptExportReportDTO {

    private boolean passed;

    private int slideCount;

    private int widthPt;

    private int heightPt;

    private int tableCount;

    private int chartCount;

    private List<String> warnings = new ArrayList<>();
}
