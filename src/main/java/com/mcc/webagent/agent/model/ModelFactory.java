package com.mcc.webagent.agent.model;

import com.mcc.webagent.common.enums.ModelProviderEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.core.model.Model;
import io.agentscope.extensions.model.dashscope.DashScopeChatModel;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 动态模型槽位工厂：基于 {@code webagent.models.slots} 装配 DashScope 或 OpenAI 兼容模型，
 * 后续扩展 {@code ppt} / {@code research} 槽位无需改动 Java 代码。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
@RequiredArgsConstructor
public class ModelFactory {

    private static final String OPENAI_API_ENV_KEY = "OPENAI-API";
    private static final String OPENAI_STANDARD_ENV_KEY = "OPENAI_API_KEY";

    private final WebAgentProperties properties;
    private final Environment environment;
    private final Map<String, Model> cache = new ConcurrentHashMap<>(8);

    /**
     * 获取指定内置槽位的流式模型实例。
     *
     * @param slot 模型槽位枚举
     * @return 流式模型实例
     */
    public Model getModel(ModelSlotEnum slot) {
        return getModel(slot.getCode());
    }

    /**
     * 按首选槽位获取流式模型，未配置时自动降级回退至 {@link ModelSlotEnum#CHAT}（全库唯一降级入口）。
     */
    public Model getModelOrFallback(ModelSlotEnum preferredSlot) {
        return getModel(resolveEffectiveSlot(preferredSlot));
    }

    /**
     * 解析实际生效的模型槽位：优先使用首选槽位，未配置时回退 {@link ModelSlotEnum#CHAT}。
     */
    public ModelSlotEnum resolveEffectiveSlot(ModelSlotEnum preferredSlot) {
        ModelSlotEnum preferred = preferredSlot != null ? preferredSlot : ModelSlotEnum.CHAT;
        return hasSlot(preferred) ? preferred : ModelSlotEnum.CHAT;
    }

    /**
     * 按候选顺序解析首个可用槽位名（全部不可用时返回 {@code null}）。
     */
    public String resolveFirstAvailableSlot(String... candidates) {
        if (candidates == null) {
            return null;
        }
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank() && hasSlot(candidate.trim())) {
                return candidate.trim();
            }
        }
        return null;
    }

    /**
     * 按动态槽位名获取或构建流式模型实例。
     *
     * @param slotName 槽位名称
     * @return 流式模型实例
     */
    public Model getModel(String slotName) {
        return cache.computeIfAbsent(slotName, this::buildModel);
    }

    /**
     * 判断指定槽位是否已配置。
     *
     * @param slot 模型槽位枚举
     * @return 已配置返回 {@code true}
     */
    public boolean hasSlot(ModelSlotEnum slot) {
        return hasSlot(slot.getCode());
    }

    /**
     * 判断指定槽位名是否已完整可用（包含非空 {@code model} 且存在可解析的非空 API Key）。
     * 避免默认配置中的占位槽位（如未单独配密钥的 {@code ppt}/{@code memory}）阻断自动回退至 {@code chat} 槽位。
     *
     * @param slotName 槽位名称
     * @return 已配置且具备可用 API Key 时返回 {@code true}
     */
    public boolean hasSlot(String slotName) {
        Map<String, WebAgentProperties.ModelSlot> slots = properties.getModels().getSlots();
        if (slots == null || !slots.containsKey(slotName)) {
            return false;
        }
        WebAgentProperties.ModelSlot slot = slots.get(slotName);
        if (slot == null || slot.getModel() == null || slot.getModel().isBlank()) {
            return false;
        }
        ModelProviderEnum provider = ModelProviderEnum.fromCode(slot.getProvider())
                .orElse(ModelProviderEnum.OPENAI);
        return !resolveApiKey(provider, slot).isBlank();
    }

    /**
     * 返回指定槽位配置的模型名。
     *
     * @param slot 模型槽位枚举
     * @return 模型标识
     */
    public String getModelName(ModelSlotEnum slot) {
        return resolveSlot(slot.getCode()).getModel();
    }

    private Model buildModel(String slotName) {
        WebAgentProperties.ModelSlot slot = resolveSlot(slotName);
        ModelProviderEnum provider = ModelProviderEnum.fromCode(slot.getProvider())
                .orElse(ModelProviderEnum.OPENAI);
        String modelName = slot.getModel();
        if (modelName == null || modelName.isBlank()) {
            throw new IllegalStateException("模型槽位未配置 model：" + slotName);
        }

        String apiKey = resolveApiKey(provider, slot);
        if (apiKey.isBlank()) {
            throw new IllegalStateException("模型槽位未配置 API Key：" + slotName);
        }

        switch (provider) {
            case OPENAI -> {
                OpenAIChatModel.Builder builder = OpenAIChatModel.builder()
                        .apiKey(apiKey)
                        .modelName(modelName)
                        .stream(true);
                String baseUrl = resolveOpenAiBaseUrl(slotName, slot);
                if (!baseUrl.isBlank()) {
                    builder.baseUrl(baseUrl);
                }
                return builder.build();
            }
            case DASHSCOPE -> {
                DashScopeChatModel.Builder builder = DashScopeChatModel.builder()
                        .apiKey(apiKey)
                        .modelName(modelName)
                        .stream(true);
                String baseUrl = firstNonBlank(slot.getBaseUrl(), properties.getDashscope().getBaseUrl());
                if (!baseUrl.isBlank()) {
                    builder.baseUrl(baseUrl);
                }
                return builder.build();
            }
            default -> throw new IllegalStateException("不支持的模型协议：" + provider);
        }
    }

    private String resolveOpenAiBaseUrl(String slotName, WebAgentProperties.ModelSlot slot) {
        if (slot.getBaseUrl() != null && !slot.getBaseUrl().isBlank()) {
            return slot.getBaseUrl().trim();
        }
        if (!ModelSlotEnum.CHAT.getCode().equals(slotName)) {
            Map<String, WebAgentProperties.ModelSlot> slots = properties.getModels().getSlots();
            WebAgentProperties.ModelSlot chatSlot = slots != null ? slots.get(ModelSlotEnum.CHAT.getCode()) : null;
            if (chatSlot != null && chatSlot.getBaseUrl() != null && !chatSlot.getBaseUrl().isBlank()) {
                return chatSlot.getBaseUrl().trim();
            }
        }
        return "";
    }

    private String resolveApiKey(ModelProviderEnum provider, WebAgentProperties.ModelSlot slot) {
        String slotKey = slot.getApiKey();
        if (slotKey != null && !slotKey.isBlank()) {
            return slotKey.trim();
        }
        if (provider == ModelProviderEnum.OPENAI) {
            for (String envKey : new String[]{OPENAI_STANDARD_ENV_KEY, OPENAI_API_ENV_KEY}) {
                String fromEnv = environment != null ? environment.getProperty(envKey) : null;
                if (fromEnv != null && !fromEnv.isBlank()) {
                    return fromEnv.trim();
                }
                String sysEnv = System.getenv(envKey);
                if (sysEnv != null && !sysEnv.isBlank()) {
                    return sysEnv.trim();
                }
            }
        }
        return firstNonBlank(properties.getDashscope().getApiKey(), "");
    }

    private WebAgentProperties.ModelSlot resolveSlot(String slotName) {
        Map<String, WebAgentProperties.ModelSlot> slots = properties.getModels().getSlots();
        if (slots == null || !slots.containsKey(slotName)) {
            throw new IllegalStateException("未找到模型槽位配置：" + slotName);
        }
        return slots.get(slotName);
    }

    private static String firstNonBlank(String primary, String fallback) {
        if (primary != null && !primary.isBlank()) {
            return primary.trim();
        }
        if (fallback != null && !fallback.isBlank()) {
            return fallback.trim();
        }
        return "";
    }
}
