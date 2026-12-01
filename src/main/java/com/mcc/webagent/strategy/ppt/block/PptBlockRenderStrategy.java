package com.mcc.webagent.strategy.ppt.block;

import java.util.Locale;
import java.util.Set;

/**
 * PPT 内容块渲染策略接口（三要素策略：接口 + N 个块类型实现 + {@link PptBlockRenderExecutor} 分发器）。
 *
 * @author web-agent
 * @since 2026-12-02
 */
public interface PptBlockRenderStrategy {

    /**
     * 声明本策略负责渲染的内容块类型集合（小写，支持如 {@code callout} / {@code quote} 别名）。
     */
    Set<String> supportedTypes();

    /**
     * 判断是否支持指定块类型。
     */
    default boolean supports(String blockType) {
        return blockType != null && supportedTypes().contains(blockType.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * 将单个内容块渲染到目标幻灯片。
     */
    void render(PptBlockRenderContext context);
}
