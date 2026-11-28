package com.mcc.webagent.manager;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.model.dto.PptFlexNodeDTO;
import com.mcc.webagent.model.dto.PptThemeDTO;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * PPT 主题与 Flex 布局预设资产库管理器：后端为唯一真源（{@code classpath:ppt/themes/*.json}），
 * 启动时加载并缓存，供渲染器、Prompt 提示与前端 {@code GET /api/ppt/themes} 共享。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Component
public class PptCatalogManager {

    private static final Logger logger = LoggerFactory.getLogger(PptCatalogManager.class);
    private static final List<String> THEME_IDS = List.of("editorial", "corporate", "minimal", "dark");
    private static final String PRESETS_PATH = "ppt/flex-presets/presets.json";

    private final ObjectMapper jackson2;
    private final WebAgentProperties properties;

    private final Map<String, PptThemeDTO> themesById = new LinkedHashMap<>(8);
    private List<FlexPreset> presets = Collections.emptyList();

    public record FlexPreset(String id, String name, String description, PptFlexNodeDTO layoutTree) {
    }

    public PptCatalogManager(
            @Qualifier("jackson2ObjectMapper") ObjectMapper jackson2,
            WebAgentProperties properties) {
        this.jackson2 = jackson2;
        this.properties = properties;
    }

    @PostConstruct
    public void init() {
        loadThemes();
        loadPresets();
    }

    public List<PptThemeDTO> listThemes() {
        ensureLoaded();
        return List.copyOf(themesById.values());
    }

    public PptThemeDTO getThemeOrDefault(String themeId) {
        ensureLoaded();
        if (themeId != null && !themeId.isBlank()) {
            PptThemeDTO exact = themesById.get(themeId.trim());
            if (exact != null) {
                return exact;
            }
        }
        String defaultId = properties != null && properties.getPpt() != null
                ? properties.getPpt().getDefaultThemeId()
                : "editorial";
        PptThemeDTO def = themesById.get(defaultId);
        if (def != null) {
            return def;
        }
        return themesById.values().iterator().next();
    }

    public boolean hasTheme(String themeId) {
        ensureLoaded();
        return themeId != null && themesById.containsKey(themeId.trim());
    }

    public List<FlexPreset> listPresets() {
        ensureLoaded();
        return presets;
    }

    public String buildPresetSummaryForPrompt() {
        ensureLoaded();
        StringBuilder sb = new StringBuilder();
        for (FlexPreset p : presets) {
            sb.append("- ").append(p.id()).append(": ").append(p.name())
                    .append("（").append(p.description()).append("）\n");
        }
        return sb.toString();
    }

    private void ensureLoaded() {
        if (themesById.isEmpty()) {
            synchronized (this) {
                if (themesById.isEmpty()) {
                    loadThemes();
                    loadPresets();
                }
            }
        }
    }

    private void loadThemes() {
        themesById.clear();
        for (String id : THEME_IDS) {
            String path = "ppt/themes/" + id + ".json";
            try (InputStream in = new ClassPathResource(path).getInputStream()) {
                PptThemeDTO theme = jackson2.readValue(in, PptThemeDTO.class);
                if (theme != null && theme.getId() != null) {
                    themesById.put(theme.getId(), theme);
                }
            } catch (Exception e) {
                logger.error("加载 PPT 主题资源失败：{}", path, e);
                throw new IllegalStateException("加载 PPT 主题失败：" + path, e);
            }
        }
    }

    private void loadPresets() {
        try (InputStream in = new ClassPathResource(PRESETS_PATH).getInputStream()) {
            List<FlexPreset> loaded = jackson2.readValue(in, new TypeReference<>() {});
            this.presets = loaded != null ? List.copyOf(loaded) : Collections.emptyList();
        } catch (Exception e) {
            logger.warn("加载 PPT Flex 预设失败，降级为空列表：{}", e.getMessage());
            this.presets = new ArrayList<>();
        }
    }
}
