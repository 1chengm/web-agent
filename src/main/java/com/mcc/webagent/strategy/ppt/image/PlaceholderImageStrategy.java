package com.mcc.webagent.strategy.ppt.image;

import com.mcc.webagent.model.dto.PptThemeDTO;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * 矢量占位配图策略（{@code code = "placeholder"}）：
 * 直接返回空资源，由渲染层绘制与当前主题配色协调的原生圆角矢量占位卡片。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
public class PlaceholderImageStrategy implements PptImageStrategy {

    public static final String CODE = "placeholder";

    @Override
    public String getCode() {
        return CODE;
    }

    @Override
    public Optional<ImageAsset> generate(
            ImagePromptContext ctx,
            PptThemeDTO theme,
            double widthPt,
            double heightPt) {
        return Optional.empty();
    }
}
