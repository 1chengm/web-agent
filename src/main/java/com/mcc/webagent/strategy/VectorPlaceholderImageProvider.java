package com.mcc.webagent.strategy;

import com.mcc.webagent.model.dto.PptThemeDTO;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * V1 默认配图策略实现：{@code IMAGES} 阶段直通返回空资源，
 * 由 {@link com.mcc.webagent.manager.PptxRenderManager} 绘制与当前主题配色协调的原生圆角矢量占位卡片。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Component
public class VectorPlaceholderImageProvider implements PptImageProvider {

    @Override
    public Optional<ImageAsset> resolveImageBytes(String prompt, PptThemeDTO theme) {
        return Optional.empty();
    }
}
