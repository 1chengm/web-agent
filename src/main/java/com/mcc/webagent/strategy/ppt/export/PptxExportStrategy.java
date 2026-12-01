package com.mcc.webagent.strategy.ppt.export;

import com.mcc.webagent.model.dto.PptExportReportDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.strategy.ppt.image.PptImageStrategy;

import java.util.List;
import java.util.Map;

/**
 * PPTX 演示文稿渲染导出策略接口：支持按需扩展不同渲染引擎（当前默认实现为纯 Java Apache POI OOXML 导出）。
 *
 * @author web-agent
 * @since 2026-11-29
 */
public interface PptxExportStrategy {

    /**
     * 渲染与回读结果包装。
     */
    record RenderResult(byte[] pptxBytes, PptExportReportDTO report) {
    }

    /**
     * 将结构化幻灯片列表渲染为原生 {@code .pptx} 字节流并执行回读校验。
     *
     * @param deckTitle         演示文稿标题
     * @param slides            幻灯片结构列表
     * @param theme             主题配色配置
     * @param preResolvedImages 预先并发生成并缓存的配图资产表（key 为 {@code pageIndex:blockId}）
     * @return 渲染结果（含字节流与导出质检报告）
     */
    RenderResult renderAndVerify(
            String deckTitle,
            List<PptSlideDTO> slides,
            PptThemeDTO theme,
            Map<String, PptImageStrategy.ImageAsset> preResolvedImages);
}
