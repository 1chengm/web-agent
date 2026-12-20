package com.mcc.webagent.common.util;

import com.fasterxml.jackson.core.type.TypeReference;
import com.mcc.webagent.model.dto.PptFlexNodeDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * PPT 内置视觉主题与 Flex 布局预设只读资产目录（纯静态类路径资源加载，零数据库/Bean 依赖）：
 * 后端为唯一真源（{@code classpath:ppt/themes/*.json} 与 {@code presets.json}），
 * 供渲染器、Prompt 提示词与前端 {@code GET /api/ppt-decks/themes} 共享。
 *
 * @author web-agent
 * @since 2026-12-06
 */
@Slf4j
public final class PptThemeCatalog {

    private static final List<String> THEME_IDS = List.of("editorial", "corporate", "minimal", "dark");
    private static final String PRESETS_PATH = "ppt/flex-presets/presets.json";
    private static final String FALLBACK_DEFAULT_THEME = "editorial";

    public record FlexPreset(String id, String name, String description, PptFlexNodeDTO layoutTree) {
    }

    private static final class Holder {
        static final Map<String, PptThemeDTO> THEMES = loadThemes();
        static final List<FlexPreset> PRESETS = loadPresets();
    }

    private PptThemeCatalog() {
    }

    public static List<PptThemeDTO> listThemes() {
        return List.copyOf(Holder.THEMES.values());
    }

    public static PptThemeDTO getThemeOrDefault(String themeId, String configuredDefaultId) {
        if (themeId != null && !themeId.isBlank()) {
            PptThemeDTO exact = Holder.THEMES.get(themeId.trim());
            if (exact != null) {
                return exact;
            }
        }
        String defaultId = (configuredDefaultId != null && !configuredDefaultId.isBlank())
                ? configuredDefaultId.trim()
                : FALLBACK_DEFAULT_THEME;
        PptThemeDTO def = Holder.THEMES.get(defaultId);
        return def != null ? def : Holder.THEMES.values().iterator().next();
    }

    public static PptThemeDTO getThemeOrDefault(String themeId) {
        return getThemeOrDefault(themeId, FALLBACK_DEFAULT_THEME);
    }

    public static boolean hasTheme(String themeId) {
        return themeId != null && Holder.THEMES.containsKey(themeId.trim());
    }

    public static List<FlexPreset> listPresets() {
        return Holder.PRESETS;
    }

    public static String buildPresetSummaryForPrompt() {
        StringBuilder sb = new StringBuilder();
        for (FlexPreset p : Holder.PRESETS) {
            sb.append("- ").append(p.id()).append(": ").append(p.name())
                    .append("（").append(p.description()).append("）\n");
        }
        return sb.toString();
    }

    private static Map<String, PptThemeDTO> loadThemes() {
        Map<String, PptThemeDTO> loaded = new LinkedHashMap<>(8);
        for (String id : THEME_IDS) {
            String path = "ppt/themes/" + id + ".json";
            try (InputStream in = new ClassPathResource(path, PptThemeCatalog.class.getClassLoader()).getInputStream()) {
                PptThemeDTO theme = JsonUtils.fromJson(in, PptThemeDTO.class);
                if (theme != null && theme.getId() != null) {
                    loaded.put(theme.getId(), theme);
                }
            } catch (Exception e) {
                log.error("加载 PPT 主题资源失败：{}", path, e);
                throw new IllegalStateException("加载 PPT 主题失败：" + path, e);
            }
        }
        return Collections.unmodifiableMap(loaded);
    }

    private static List<FlexPreset> loadPresets() {
        try (InputStream in = new ClassPathResource(PRESETS_PATH, PptThemeCatalog.class.getClassLoader()).getInputStream()) {
            List<FlexPreset> loaded = JsonUtils.fromJson(in, new TypeReference<>() {});
            return loaded != null ? List.copyOf(loaded) : Collections.emptyList();
        } catch (Exception e) {
            log.warn("加载 PPT Flex 预设失败，降级为空列表：{}", e.getMessage());
            return Collections.emptyList();
        }
    }
}
