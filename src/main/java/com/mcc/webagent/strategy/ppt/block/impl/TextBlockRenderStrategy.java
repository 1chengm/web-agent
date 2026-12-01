package com.mcc.webagent.strategy.ppt.block.impl;

import com.mcc.webagent.strategy.ppt.block.PoiRenderHelper;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderContext;
import com.mcc.webagent.strategy.ppt.block.PptBlockRenderStrategy;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * 文本内容块渲染策略（{@code type = "text"}，兼作未知块类型的默认兜底实现）。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
public class TextBlockRenderStrategy implements PptBlockRenderStrategy {

    @Override
    public Set<String> supportedTypes() {
        return Set.of("text");
    }

    @Override
    public void render(PptBlockRenderContext ctx) {
        PoiRenderHelper.renderTextCard(ctx.slide(), ctx.block(), ctx.rect(), ctx.theme());
    }
}
