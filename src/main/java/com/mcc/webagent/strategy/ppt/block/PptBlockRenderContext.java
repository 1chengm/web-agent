package com.mcc.webagent.strategy.ppt.block;

import com.mcc.webagent.common.util.PptLayoutUtils;
import com.mcc.webagent.model.dto.PptBlockDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.strategy.ppt.image.PptImageStrategy;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFSlide;

import java.util.Map;

/**
 * 单个 PPT 内容块渲染上下文（不可变值对象，供各 {@link PptBlockRenderStrategy} 实现消费）。
 *
 * @param ppt        目标演示文稿对象
 * @param slide      当前正在绘制的幻灯片页
 * @param slideDto   当前页结构化数据
 * @param block      待渲染的内容块
 * @param rect       布局引擎求解后的区域坐标（pt）
 * @param theme      视觉主题配置
 * @param imageCache 预解析配图资产表（key 为 {@code pageIndex:blockId}）
 * @author web-agent
 * @since 2026-12-02
 */
public record PptBlockRenderContext(
        XMLSlideShow ppt,
        XSLFSlide slide,
        PptSlideDTO slideDto,
        PptBlockDTO block,
        PptLayoutUtils.RectPt rect,
        PptThemeDTO theme,
        Map<String, PptImageStrategy.ImageAsset> imageCache) {
}
