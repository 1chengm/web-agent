package com.mcc.webagent.agent.model;

import com.mcc.webagent.common.enums.ModelProtocolEnum;
import com.mcc.webagent.common.enums.ModelProviderEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.util.ExpiringCache;
import com.mcc.webagent.config.WebAgentProperties;
import io.agentscope.core.model.Model;
import io.agentscope.extensions.model.anthropic.AnthropicChatModel;
import io.agentscope.extensions.model.dashscope.DashScopeChatModel;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 动态模型槽位工厂：基于 {@code webagent.models.slots} 装配 DashScope 或 OpenAI 兼容模型，
 * 对外仅暴露 {@link #resolve} / {@link #resolveOptional} / {@link #resolveFirstAvailable} 三个高内聚入口，
 * 通过 {@link ResolvedModel} 一次返回生效槽位、模型标识与流式实例。
 *
 * @author mcc
 * @since 2026-11-24
 */
@Component
@RequiredArgsConstructor
public class ModelFactory {

    public static final int DEFAULT_CONTEXT_WINDOW = 1_000_000;
    public static final String PLATFORM_MODEL_REF = "platform";

    private static final String OPENAI_API_ENV_KEY = "OPENAI-API";
    private static final String OPENAI_STANDARD_ENV_KEY = "OPENAI_API_KEY";
    private static final int CUSTOM_MODEL_CACHE_CAPACITY = 256;
    private static final long CUSTOM_MODEL_CACHE_TTL_MS = Duration.ofMinutes(30).toMillis();

    private final WebAgentProperties properties;
    private final Environment environment;
    private final Map<String, Model> cache = new ConcurrentHashMap<>(8);
    private final ExpiringCache<Model> customModelCache = new ExpiringCache<>(CUSTOM_MODEL_CACHE_CAPACITY);

    /**
     * 已解析的模型装配结果：一次性封装生效槽位、动态槽位名、模型标识、流式 {@link Model} 实例、
     * 上下文窗口容量与协议/归属元信息（平台模型 vs 用户自定义 BYOK）。
     */
    @Getter
    @AllArgsConstructor
    public static final class ResolvedModel {

        private final ModelSlotEnum slot;
        private final String slotName;
        private final String modelName;
        private final Model model;
        private final int contextWindow;
        private final ModelProtocolEnum protocol;
        private final boolean platformManaged;
        private final boolean supportsThinking;
        private final String modelRef;

        public ResolvedModel(ModelSlotEnum slot, String slotName, String modelName, Model model) {
            this(slot, slotName, modelName, model, DEFAULT_CONTEXT_WINDOW,
                    ModelProtocolEnum.OPENAI_COMPAT, true, true, PLATFORM_MODEL_REF);
        }

        public ResolvedModel(ModelSlotEnum slot, String slotName, String modelName, Model model, int contextWindow) {
            this(slot, slotName, modelName, model, contextWindow,
                    ModelProtocolEnum.OPENAI_COMPAT, true, true, PLATFORM_MODEL_REF);
        }
    }

    /**
     * 获取或构建用户自定义 BYOK 流式模型实例（有界 LRU TTL 缓存，窗口统一沿用默认 1M）。
     */
    public Model getOrCreateCustomModel(
            Long providerId,
            long versionEpochMs,
            ModelProtocolEnum protocol,
            String baseUrl,
            String apiKey,
            String modelId) {
        String cacheKey = providerId + ":" + versionEpochMs + ":" + protocol.getCode() + ":" + modelId;
        return customModelCache.computeIfAbsentOrExpired(
                cacheKey,
                CUSTOM_MODEL_CACHE_TTL_MS,
                () -> buildCustomModel(protocol, baseUrl, apiKey, modelId, true));
    }

    /**
     * 构造一次性连通性探针模型（不进缓存）。
     */
    public Model buildProbeModel(
            ModelProtocolEnum protocol, String baseUrl, String apiKey, String modelId) {
        return buildCustomModel(protocol, baseUrl, apiKey, modelId, false);
    }

    private Model buildCustomModel(
            ModelProtocolEnum protocol, String baseUrl, String apiKey, String modelId, boolean stream) {
        if (protocol == ModelProtocolEnum.ANTHROPIC) {
            AnthropicChatModel.Builder builder = AnthropicChatModel.builder()
                    .apiKey(apiKey)
                    .modelName(modelId)
                    .contextWindowSize(DEFAULT_CONTEXT_WINDOW)
                    .stream(stream);
            if (baseUrl != null && !baseUrl.isBlank()) {
                builder.baseUrl(baseUrl.trim());
            }
            return builder.build();
        }
        OpenAIChatModel.Builder builder = OpenAIChatModel.builder()
                .apiKey(apiKey)
                .modelName(modelId)
                .contextWindowSize(DEFAULT_CONTEXT_WINDOW)
                .stream(stream);
        if (baseUrl != null && !baseUrl.isBlank()) {
            builder.baseUrl(baseUrl.trim());
        }
        return builder.build();
    }

    /**
     * 按首选内置槽位解析可用模型，未配置时自动降级回退至 {@link ModelSlotEnum#CHAT}（全库唯一降级入口）。
     *
     * @param preferredSlot 首选内置槽位
     * @return 生效的完整模型装配结果
     */
    public ResolvedModel resolve(ModelSlotEnum preferredSlot) {
        ModelSlotEnum preferred = preferredSlot != null ? preferredSlot : ModelSlotEnum.CHAT;
        ModelSlotEnum effectiveSlot = hasSlot(preferred.getCode()) ? preferred : ModelSlotEnum.CHAT;
        return buildResolved(effectiveSlot, effectiveSlot.getCode());
    }

    /**
     * 按首选内置槽位可选解析可用模型（未配置任何可用槽位时返回 {@link Optional#empty()}，不抛异常）。
     */
    public Optional<ResolvedModel> resolveOptional(ModelSlotEnum preferredSlot) {
        ModelSlotEnum preferred = preferredSlot != null ? preferredSlot : ModelSlotEnum.CHAT;
        ModelSlotEnum effectiveSlot = hasSlot(preferred.getCode()) ? preferred : ModelSlotEnum.CHAT;
        if (!hasSlot(effectiveSlot.getCode())) {
            return Optional.empty();
        }
        return Optional.of(buildResolved(effectiveSlot, effectiveSlot.getCode()));
    }

    /**
     * 按候选顺序解析首个可用的动态槽位模型（全部不可用时返回 {@link Optional#empty()}）。
     *
     * @param candidateSlots 候选槽位名列表（如 {@code router -> memory -> chat}）
     * @return 首个可用槽位的完整模型装配结果
     */
    public Optional<ResolvedModel> resolveFirstAvailable(String... candidateSlots) {
        if (candidateSlots == null) {
            return Optional.empty();
        }
        for (String candidate : candidateSlots) {
            if (candidate != null && !candidate.isBlank()) {
                String trimmed = candidate.trim();
                if (hasSlot(trimmed)) {
                    ModelSlotEnum enumSlot = ModelSlotEnum.fromCode(trimmed).orElse(null);
                    return Optional.of(buildResolved(enumSlot, trimmed));
                }
            }
        }
        return Optional.empty();
    }

    private ResolvedModel buildResolved(ModelSlotEnum enumSlot, String slotName) {
        WebAgentProperties.ModelSlot slot = requireSlot(slotName);
        Model model = cache.computeIfAbsent(slotName, this::buildModel);
        int contextWindow = resolveWindow(slot.getContextWindow(), model);
        return new ResolvedModel(enumSlot, slotName, slot.getModel(), model, contextWindow);
    }

    private boolean hasSlot(String slotName) {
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

    private Model buildModel(String slotName) {
        WebAgentProperties.ModelSlot slot = requireSlot(slotName);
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
        return switch (provider) {
            case OPENAI -> buildOpenAiModel(slotName, slot, modelName, apiKey);
            case DASHSCOPE -> buildDashScopeModel(slot, modelName, apiKey);
        };
    }

    private Model buildOpenAiModel(
            String slotName, WebAgentProperties.ModelSlot slot, String modelName, String apiKey) {
        OpenAIChatModel.Builder builder = OpenAIChatModel.builder()
                .apiKey(apiKey)
                .modelName(modelName)
                .stream(true);
        if (slot.getContextWindow() > 0) {
            builder.contextWindowSize(slot.getContextWindow());
        }
        String baseUrl = slot.getBaseUrl();
        if ((baseUrl == null || baseUrl.isBlank()) && !ModelSlotEnum.CHAT.getCode().equals(slotName)) {
            Map<String, WebAgentProperties.ModelSlot> slots = properties.getModels().getSlots();
            WebAgentProperties.ModelSlot chatSlot = slots != null ? slots.get(ModelSlotEnum.CHAT.getCode()) : null;
            baseUrl = chatSlot != null ? chatSlot.getBaseUrl() : null;
        }
        if (baseUrl != null && !baseUrl.isBlank()) {
            builder.baseUrl(baseUrl.trim());
        }
        return builder.build();
    }

    private Model buildDashScopeModel(WebAgentProperties.ModelSlot slot, String modelName, String apiKey) {
        DashScopeChatModel.Builder builder = DashScopeChatModel.builder()
                .apiKey(apiKey)
                .modelName(modelName)
                .multimodalModelPatterns(List.of("qwen4"))
                .stream(true);
        if (slot.getContextWindow() > 0) {
            builder.contextWindowSize(slot.getContextWindow());
        }
        String baseUrl = firstNonBlank(slot.getBaseUrl(), properties.getDashscope().getBaseUrl());
        if (!baseUrl.isBlank()) {
            builder.baseUrl(baseUrl);
        }
        return builder.build();
    }

    private static int resolveWindow(int configuredWindow, Model model) {
        if (configuredWindow > 0) {
            return configuredWindow;
        }
        if (model != null && model.getContextWindowSize() > 0) {
            return model.getContextWindowSize();
        }
        return DEFAULT_CONTEXT_WINDOW;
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

    private WebAgentProperties.ModelSlot requireSlot(String slotName) {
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
