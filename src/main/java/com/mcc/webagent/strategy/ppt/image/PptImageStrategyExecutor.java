package com.mcc.webagent.strategy.ppt.image;

import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.PptThemeDTO;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * PPT 配图策略分发器：
 * 启动期将全部 {@link PptImageStrategy} 按 {@code code} 编译为不可变 {@link Map}（重复/空 {@code code} 立即 Fail-Fast），
 * 运行期按配置（{@code webagent.ppt.image.enabled} / {@code provider}）或显式 {@code code} 执行 O(1) 路由；
 * 关闭开关或指定 {@code placeholder} 时直接返回 {@link Optional#empty()} 由渲染层绘制原生矢量占位卡片。
 *
 * @author web-agent
 * @since 2026-12-02
 */
@Component
public class PptImageStrategyExecutor {

    public static final String PLACEHOLDER_PROVIDER_CODE = "placeholder";

    private static final String DEFAULT_PROVIDER_CODE = "qwen";

    private final Map<String, PptImageStrategy> strategyMap;
    private final WebAgentProperties properties;

    public PptImageStrategyExecutor(List<PptImageStrategy> strategies, WebAgentProperties properties) {
        Map<String, PptImageStrategy> map = new LinkedHashMap<>();
        if (strategies != null) {
            for (PptImageStrategy strategy : strategies) {
                if (strategy == null) {
                    continue;
                }
                String code = normalizeCode(strategy.getCode());
                if (code.isEmpty()) {
                    throw new IllegalStateException(
                            "PptImageStrategy 缺少有效 code: " + strategy.getClass().getName());
                }
                PptImageStrategy previous = map.put(code, strategy);
                if (previous != null) {
                    throw new IllegalStateException(
                            "检测到重复的 PptImageStrategy code=" + code + "："
                                    + previous.getClass().getSimpleName() + " 与 "
                                    + strategy.getClass().getSimpleName());
                }
            }
        }
        this.strategyMap = Collections.unmodifiableMap(map);
        this.properties = properties;
    }

    /**
     * 按配置路由配图策略：当 {@code enabled = false} 或 {@code provider = placeholder} 时直接返回空（矢量占位），
     * 否则按 {@code webagent.ppt.image.provider}（默认 {@code qwen}）执行 O(1) 分发。
     */
    public Optional<PptImageStrategy.ImageAsset> resolve(
            PptImageStrategy.ImagePromptContext ctx,
            PptThemeDTO theme,
            double widthPt,
            double heightPt) {
        WebAgentProperties.Ppt.Image cfg = properties != null ? properties.getPpt().getImage() : null;
        if (cfg == null || !cfg.isEnabled()) {
            return Optional.empty();
        }
        String configuredCode = normalizeCode(cfg.getProvider());
        String effectiveCode = configuredCode.isEmpty() ? DEFAULT_PROVIDER_CODE : configuredCode;
        return execute(effectiveCode, ctx, theme, widthPt, heightPt);
    }

    /**
     * 按显式策略编码 O(1) 分发执行；{@code placeholder} 直接返回空，未知编码抛出 {@link IllegalArgumentException}。
     */
    public Optional<PptImageStrategy.ImageAsset> execute(
            String code,
            PptImageStrategy.ImagePromptContext ctx,
            PptThemeDTO theme,
            double widthPt,
            double heightPt) {
        String normalized = normalizeCode(code);
        if (PLACEHOLDER_PROVIDER_CODE.equals(normalized)) {
            return Optional.empty();
        }
        PptImageStrategy strategy = strategyMap.get(normalized);
        if (strategy == null) {
            throw new IllegalArgumentException("未知 PPT 配图策略: " + code);
        }
        return strategy.generate(ctx, theme, widthPt, heightPt);
    }

    private static String normalizeCode(String code) {
        return code == null ? "" : code.trim().toLowerCase(Locale.ROOT);
    }
}
