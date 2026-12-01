package com.mcc.webagent.strategy.ppt.block;

import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * PPT 内容块渲染策略分发器（三要素之 Executor）：
 * 启动期按 {@link PptBlockRenderStrategy#supportedTypes()} 构建不可变 O(1) 路由表（重复/空类型启动即 Fail-Fast），
 * 运行期按 {@code block.type} 分发，未识别类型统一兜底到 {@code text} 策略。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
public class PptBlockRenderExecutor {

    private static final String DEFAULT_BLOCK_TYPE = "text";

    private final Map<String, PptBlockRenderStrategy> strategyMap;
    private final PptBlockRenderStrategy defaultStrategy;

    public PptBlockRenderExecutor(List<PptBlockRenderStrategy> strategies) {
        Map<String, PptBlockRenderStrategy> map = new LinkedHashMap<>();
        if (strategies != null) {
            for (PptBlockRenderStrategy strategy : strategies) {
                if (strategy == null) {
                    continue;
                }
                Set<String> types = strategy.supportedTypes();
                if (types == null || types.isEmpty()) {
                    throw new IllegalStateException(
                            "PptBlockRenderStrategy 未声明 supportedTypes: " + strategy.getClass().getName());
                }
                for (String rawType : types) {
                    String normalized = normalizeType(rawType);
                    if (normalized.isEmpty()) {
                        throw new IllegalStateException(
                                "PptBlockRenderStrategy 包含空白块类型: " + strategy.getClass().getName());
                    }
                    PptBlockRenderStrategy previous = map.put(normalized, strategy);
                    if (previous != null) {
                        throw new IllegalStateException(
                                "检测到重复的 PptBlockRenderStrategy type=" + normalized + "："
                                        + previous.getClass().getSimpleName() + " 与 "
                                        + strategy.getClass().getSimpleName());
                    }
                }
            }
        }
        PptBlockRenderStrategy fallback = map.get(DEFAULT_BLOCK_TYPE);
        if (fallback == null) {
            throw new IllegalStateException("缺少默认兜底块渲染策略: " + DEFAULT_BLOCK_TYPE);
        }
        this.strategyMap = Collections.unmodifiableMap(map);
        this.defaultStrategy = fallback;
    }

    /**
     * 按块类型 O(1) 路由渲染；未知类型自动回退至 {@code text} 策略。
     */
    public void render(PptBlockRenderContext context) {
        String rawType = context.block() != null ? context.block().getType() : null;
        String normalized = normalizeType(rawType);
        PptBlockRenderStrategy strategy = strategyMap.getOrDefault(normalized, defaultStrategy);
        strategy.render(context);
    }

    private static String normalizeType(String type) {
        return type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
    }
}
