package com.mcc.webagent.service.impl;

import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.ModelProtocolEnum;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.AesGcmCryptoUtils;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.common.util.PublicUrlGuardUtils;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.manager.UserModelProviderManager;
import com.mcc.webagent.model.dto.ProviderModelItemDTO;
import com.mcc.webagent.model.po.UserModelProviderPO;
import com.mcc.webagent.model.po.UserPO;
import com.mcc.webagent.model.request.DeleteModelProviderRequest;
import com.mcc.webagent.model.request.SaveModelProviderRequest;
import com.mcc.webagent.model.request.TestModelProviderRequest;
import com.mcc.webagent.model.vo.AvailableModelGroupVO;
import com.mcc.webagent.model.vo.AvailableModelOptionVO;
import com.mcc.webagent.model.vo.AvailableModelsVO;
import com.mcc.webagent.model.vo.ModelProviderVO;
import com.mcc.webagent.model.vo.TestModelProviderVO;
import com.mcc.webagent.service.UserModelProviderService;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * {@link UserModelProviderService} 默认实现：
 * <ul>
 *   <li>第一版仅允许 {@link ModelProtocolEnum#OPENAI_COMPAT} 与 {@link ModelProtocolEnum#ANTHROPIC}；</li>
 *   <li>保存与探针前强制经过 {@link PublicUrlGuardUtils#validatePublicHttpsUri} + URL 归一化；</li>
 *   <li>API Key 经 {@link AesGcmCryptoUtils} AES-256-GCM 加密落库，对外仅返回脱敏摘要；</li>
 *   <li>单用户上限 20 个供应商，单供应商上限 50 个模型。</li>
 * </ul>
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class UserModelProviderServiceImpl implements UserModelProviderService {

    public static final int MAX_PROVIDERS_PER_USER = 20;
    public static final int MAX_MODELS_PER_PROVIDER = 50;
    public static final String CUSTOM_REF_PREFIX = "provider:";

    private static final Pattern PROVIDER_CODE_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]{1,63}$");
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(15);

    private final UserModelProviderManager providerManager;
    private final UserAccountManager userAccountManager;
    private final AesGcmCryptoUtils cryptoUtils;
    private final ModelFactory modelFactory;

    @Override
    public List<ModelProviderVO> listProviders(Long userId) {
        return providerManager.listByUserId(userId).stream()
                .map(this::toVO)
                .toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ModelProviderVO saveProvider(Long userId, SaveModelProviderRequest request) {
        if (request == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        String providerCode = normalizeProviderCode(request.getProviderCode());
        String displayName = normalizeDisplayName(request.getDisplayName());
        ModelProtocolEnum protocol = ModelProtocolEnum.fromCode(request.getProtocol())
                .orElseThrow(() -> BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "仅支持 OPENAI_COMPAT 或 ANTHROPIC 协议"));
        String normalizedBaseUrl = validateAndNormalizeUrl(protocol, request.getBaseUrl());
        List<ProviderModelItemDTO> models = normalizeModels(request.getModels());
        boolean enabled = request.getEnabled() == null || request.getEnabled();

        if (request.getId() != null && request.getId() > 0L) {
            UserModelProviderPO existing = providerManager.findOwnedById(userId, request.getId());
            if (existing == null) {
                throw BusinessException.of(ErrorCodeEnum.NOT_FOUND, "模型供应商不存在或无权操作");
            }
            UserModelProviderPO conflict = providerManager.findOwnedByCode(userId, providerCode);
            if (conflict != null && !existing.getId().equals(conflict.getId())) {
                throw BusinessException.of(ErrorCodeEnum.RESOURCE_CONFLICT, "Provider ID 已被占用：" + providerCode);
            }

            existing.setProviderCode(providerCode);
            existing.setDisplayName(displayName);
            existing.setProtocol(protocol.getCode());
            existing.setBaseUrl(normalizedBaseUrl);
            existing.setModels(models);
            existing.setEnabled(enabled);

            if (StringUtils.hasText(request.getApiKey())) {
                String rawKey = request.getApiKey().trim();
                AesGcmCryptoUtils.EncryptedPayload enc = cryptoUtils.encrypt(rawKey);
                existing.setApiKeyCiphertext(enc.ciphertext());
                existing.setApiKeyIv(enc.iv());
                existing.setApiKeyMasked(AesGcmCryptoUtils.maskApiKey(rawKey));
            }
            try {
                providerManager.updateProvider(existing);
            } catch (DuplicateKeyException e) {
                throw BusinessException.of(ErrorCodeEnum.RESOURCE_CONFLICT, "Provider ID 已被占用：" + providerCode);
            }
            return toVO(existing);
        }

        if (providerManager.countByUserId(userId) >= MAX_PROVIDERS_PER_USER) {
            throw BusinessException.of(ErrorCodeEnum.PROVIDER_LIMIT_EXCEEDED,
                    "自定义模型供应商数量已达上限（最多 " + MAX_PROVIDERS_PER_USER + " 个）");
        }
        if (providerManager.findOwnedByCode(userId, providerCode) != null) {
            throw BusinessException.of(ErrorCodeEnum.RESOURCE_CONFLICT, "Provider ID 已被占用：" + providerCode);
        }
        if (!StringUtils.hasText(request.getApiKey())) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM, "新增模型供应商必须填写 API 密钥");
        }

        String rawKey = request.getApiKey().trim();
        AesGcmCryptoUtils.EncryptedPayload enc = cryptoUtils.encrypt(rawKey);

        UserModelProviderPO po = new UserModelProviderPO();
        po.setUserId(userId);
        po.setProviderCode(providerCode);
        po.setDisplayName(displayName);
        po.setProtocol(protocol.getCode());
        po.setBaseUrl(normalizedBaseUrl);
        po.setApiKeyCiphertext(enc.ciphertext());
        po.setApiKeyIv(enc.iv());
        po.setApiKeyMasked(AesGcmCryptoUtils.maskApiKey(rawKey));
        po.setModels(models);
        po.setEnabled(enabled);

        try {
            providerManager.insertProvider(po);
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(ErrorCodeEnum.RESOURCE_CONFLICT, "Provider ID 已被占用：" + providerCode);
        }
        return toVO(po);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteProvider(Long userId, DeleteModelProviderRequest request) {
        if (request == null || request.getId() == null || request.getId() <= 0L) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM, "缺少有效的供应商 ID");
        }
        UserModelProviderPO existing = providerManager.findOwnedById(userId, request.getId());
        if (existing == null) {
            throw BusinessException.of(ErrorCodeEnum.NOT_FOUND, "模型供应商不存在或无权操作");
        }
        providerManager.deleteOwnedProvider(userId, existing.getId());
        userAccountManager.clearDefaultModelRefIfMatchesPrefix(userId, CUSTOM_REF_PREFIX + existing.getId() + ":");
    }

    @Override
    public TestModelProviderVO testProvider(Long userId, TestModelProviderRequest request) {
        if (request == null) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM);
        }
        ModelProtocolEnum protocol;
        String baseUrl;
        String apiKey;
        String modelId = StringUtils.hasText(request.getModelId()) ? request.getModelId().trim() : null;

        if (request.getProviderId() != null && request.getProviderId() > 0L) {
            UserModelProviderPO saved = providerManager.findOwnedById(userId, request.getProviderId());
            if (saved == null) {
                throw BusinessException.of(ErrorCodeEnum.NOT_FOUND, "模型供应商不存在或无权操作");
            }
            protocol = StringUtils.hasText(request.getProtocol())
                    ? ModelProtocolEnum.fromCode(request.getProtocol())
                    .orElseThrow(() -> BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "不支持的 API 协议"))
                    : ModelProtocolEnum.fromCode(saved.getProtocol()).orElse(ModelProtocolEnum.OPENAI_COMPAT);
            baseUrl = StringUtils.hasText(request.getBaseUrl())
                    ? validateAndNormalizeUrl(protocol, request.getBaseUrl())
                    : validateAndNormalizeUrl(protocol, saved.getBaseUrl());
            apiKey = StringUtils.hasText(request.getApiKey())
                    ? request.getApiKey().trim()
                    : cryptoUtils.decrypt(saved.getApiKeyCiphertext(), saved.getApiKeyIv());
            if (!StringUtils.hasText(modelId) && saved.getModels() != null && !saved.getModels().isEmpty()) {
                modelId = saved.getModels().get(0).getId();
            }
        } else {
            protocol = ModelProtocolEnum.fromCode(request.getProtocol())
                    .orElseThrow(() -> BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "仅支持 OPENAI_COMPAT 或 ANTHROPIC 协议"));
            baseUrl = validateAndNormalizeUrl(protocol, request.getBaseUrl());
            if (!StringUtils.hasText(request.getApiKey())) {
                throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM, "请填写 API 密钥后再测试连通性");
            }
            apiKey = request.getApiKey().trim();
        }

        if (!StringUtils.hasText(modelId)) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM, "请先添加至少一个模型 ID 再测试连通性");
        }

        long startMs = System.currentTimeMillis();
        try {
            Model probeModel = modelFactory.buildProbeModel(protocol, baseUrl, apiKey, modelId);
            List<Msg> probeMsgs = List.of(Msg.builder().role(MsgRole.USER).textContent("ping").build());
            GenerateOptions probeOpts = GenerateOptions.builder().maxTokens(16).build();
            probeModel.stream(probeMsgs, Collections.emptyList(), probeOpts)
                    .timeout(PROBE_TIMEOUT)
                    .blockFirst();
            long latencyMs = Math.max(1L, System.currentTimeMillis() - startMs);
            return TestModelProviderVO.builder()
                    .success(true)
                    .latencyMs(latencyMs)
                    .modelId(modelId)
                    .message("连接成功")
                    .build();
        } catch (Exception e) {
            long latencyMs = Math.max(1L, System.currentTimeMillis() - startMs);
            String reason = summarizeProbeError(e);
            log.warn("自定义模型供应商连通性测试失败：userId={}, protocol={}, baseUrl={}, modelId={}, reason={}",
                    userId, protocol.getCode(), baseUrl, modelId, reason);
            return TestModelProviderVO.builder()
                    .success(false)
                    .latencyMs(latencyMs)
                    .modelId(modelId)
                    .message(reason)
                    .build();
        }
    }

    @Override
    public AvailableModelsVO listAvailableModels(Long userId) {
        UserPO user = userAccountManager.findActiveUserById(userId);
        Optional<ModelFactory.ResolvedModel> platformResolved = modelFactory.resolveOptional(ModelSlotEnum.CHAT);
        String platformModelName = platformResolved
                .map(ModelFactory.ResolvedModel::getModelName)
                .orElse("platform-default");

        AvailableModelOptionVO platformOption = AvailableModelOptionVO.builder()
                .modelRef(ModelFactory.PLATFORM_MODEL_REF)
                .modelId(platformModelName)
                .label(platformModelName)
                .protocol(ModelProtocolEnum.OPENAI_COMPAT.getCode())
                .platformManaged(true)
                .supportsThinking(true)
                .build();

        List<UserModelProviderPO> providers = providerManager.listEnabledByUserId(userId);
        List<AvailableModelGroupVO> groups = new ArrayList<>(providers.size());
        Set<String> validRefs = new LinkedHashSet<>();
        validRefs.add(ModelFactory.PLATFORM_MODEL_REF);

        for (UserModelProviderPO provider : providers) {
            if (provider.getModels() == null || provider.getModels().isEmpty()) {
                continue;
            }
            List<AvailableModelOptionVO> options = new ArrayList<>(provider.getModels().size());
            for (ProviderModelItemDTO item : provider.getModels()) {
                if (item == null || !StringUtils.hasText(item.getId())) {
                    continue;
                }
                String modelId = item.getId().trim();
                String ref = buildModelRef(provider.getId(), modelId);
                validRefs.add(ref);
                options.add(AvailableModelOptionVO.builder()
                        .modelRef(ref)
                        .modelId(modelId)
                        .label(StringUtils.hasText(item.getLabel()) ? item.getLabel().trim() : modelId)
                        .protocol(provider.getProtocol())
                        .platformManaged(false)
                        .supportsThinking(Boolean.TRUE.equals(item.getSupportsThinking()))
                        .build());
            }
            if (!options.isEmpty()) {
                groups.add(AvailableModelGroupVO.builder()
                        .providerId(provider.getId())
                        .providerCode(provider.getProviderCode())
                        .displayName(provider.getDisplayName())
                        .protocol(provider.getProtocol())
                        .models(options)
                        .build());
            }
        }

        String defaultRef = StringUtils.hasText(user.getDefaultModelRef()) && validRefs.contains(user.getDefaultModelRef())
                ? user.getDefaultModelRef()
                : ModelFactory.PLATFORM_MODEL_REF;

        return AvailableModelsVO.builder()
                .defaultModelRef(defaultRef)
                .platformDefault(platformOption)
                .customGroups(groups)
                .build();
    }

    @Override
    public String validateAndNormalizeModelRef(Long userId, String modelRef) {
        if (!StringUtils.hasText(modelRef) || ModelFactory.PLATFORM_MODEL_REF.equalsIgnoreCase(modelRef.trim())) {
            return null;
        }
        String trimmed = modelRef.trim();
        ParsedModelRef parsed = parseCustomModelRef(trimmed);
        if (parsed == null) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "无效的模型引用格式：" + trimmed);
        }
        UserModelProviderPO provider = providerManager.findOwnedById(userId, parsed.providerId());
        if (provider == null || !Boolean.TRUE.equals(provider.getEnabled())) {
            throw BusinessException.of(ErrorCodeEnum.NOT_FOUND, "目标自定义模型供应商不存在或未启用");
        }
        ProviderModelItemDTO matched = findModelItem(provider, parsed.modelId());
        if (matched == null) {
            throw BusinessException.of(ErrorCodeEnum.NOT_FOUND, "供应商中不存在该模型：" + parsed.modelId());
        }
        return buildModelRef(provider.getId(), matched.getId().trim());
    }

    @Override
    public Optional<ModelFactory.ResolvedModel> resolveForTurn(
            Long userId,
            ModelSlotEnum defaultSlot,
            String requestedModelRef,
            String userDefaultModelRef) {
        String effectiveRef = StringUtils.hasText(requestedModelRef)
                ? requestedModelRef.trim()
                : (StringUtils.hasText(userDefaultModelRef) ? userDefaultModelRef.trim() : null);

        if (StringUtils.hasText(effectiveRef)
                && !ModelFactory.PLATFORM_MODEL_REF.equalsIgnoreCase(effectiveRef)) {
            Optional<ModelFactory.ResolvedModel> custom = tryResolveCustom(userId, defaultSlot, effectiveRef);
            if (custom.isPresent()) {
                return custom;
            }
            if (StringUtils.hasText(requestedModelRef)) {
                throw BusinessException.of(ErrorCodeEnum.NOT_FOUND, "所选自定义模型已不可用，请切换其他模型");
            }
            log.warn("用户默认自定义模型已失效，自动回退平台默认模型：userId={}, ref={}", userId, effectiveRef);
        }
        return modelFactory.resolveOptional(defaultSlot);
    }

    private Optional<ModelFactory.ResolvedModel> tryResolveCustom(
            Long userId, ModelSlotEnum defaultSlot, String modelRef) {
        ParsedModelRef parsed = parseCustomModelRef(modelRef);
        if (parsed == null || userId == null || userId <= 0L) {
            return Optional.empty();
        }
        UserModelProviderPO provider = providerManager.findOwnedById(userId, parsed.providerId());
        if (provider == null || !Boolean.TRUE.equals(provider.getEnabled())) {
            return Optional.empty();
        }
        ProviderModelItemDTO item = findModelItem(provider, parsed.modelId());
        if (item == null) {
            return Optional.empty();
        }
        ModelProtocolEnum protocol = ModelProtocolEnum.fromCode(provider.getProtocol())
                .orElse(ModelProtocolEnum.OPENAI_COMPAT);
        String safeBaseUrl = validateAndNormalizeUrl(protocol, provider.getBaseUrl());
        String apiKey = cryptoUtils.decrypt(provider.getApiKeyCiphertext(), provider.getApiKeyIv());
        long versionEpochMs = provider.getUpdatedAt() != null
                ? provider.getUpdatedAt().toInstant().toEpochMilli()
                : 0L;
        String cleanModelId = item.getId().trim();
        Model model = modelFactory.getOrCreateCustomModel(
                provider.getId(), versionEpochMs, protocol, safeBaseUrl, apiKey, cleanModelId);
        return Optional.of(new ModelFactory.ResolvedModel(
                defaultSlot,
                "custom:" + provider.getProviderCode(),
                cleanModelId,
                model,
                ModelFactory.DEFAULT_CONTEXT_WINDOW,
                protocol,
                false,
                Boolean.TRUE.equals(item.getSupportsThinking()),
                buildModelRef(provider.getId(), cleanModelId)));
    }

    private ModelProviderVO toVO(UserModelProviderPO po) {
        ModelProviderVO vo = BeanCopyUtils.copy(po, ModelProviderVO::new);
        vo.setModels(po.getModels() != null ? po.getModels() : Collections.emptyList());
        return vo;
    }

    private static String normalizeProviderCode(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM, "Provider ID 不能为空");
        }
        String code = raw.trim().toLowerCase();
        if (!PROVIDER_CODE_PATTERN.matcher(code).matches()) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM,
                    "Provider ID 须以小写字母开头，由 2-64 位小写字母、数字、短横线或下划线组成");
        }
        return code;
    }

    private static String normalizeDisplayName(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM, "显示名称不能为空");
        }
        String name = raw.trim();
        if (name.length() > 64) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "显示名称不能超过 64 个字符");
        }
        return name;
    }

    private static String validateAndNormalizeUrl(ModelProtocolEnum protocol, String rawUrl) {
        String normalized = PublicUrlGuardUtils.normalizeProviderBaseUrl(protocol, rawUrl);
        if (!StringUtils.hasText(normalized) || normalized.length() > 512) {
            throw BusinessException.of(ErrorCodeEnum.PROVIDER_URL_INVALID, "模型供应商 API 地址不能为空且不超过 512 字符");
        }
        try {
            PublicUrlGuardUtils.validatePublicHttpsUri(normalized, "模型供应商 API 地址");
        } catch (IllegalArgumentException e) {
            throw BusinessException.of(ErrorCodeEnum.PROVIDER_URL_INVALID, e.getMessage());
        }
        return normalized;
    }

    private static List<ProviderModelItemDTO> normalizeModels(List<ProviderModelItemDTO> rawModels) {
        if (rawModels == null || rawModels.isEmpty()) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "请至少配置 1 个模型");
        }
        if (rawModels.size() > MAX_MODELS_PER_PROVIDER) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM,
                    "单个供应商最多配置 " + MAX_MODELS_PER_PROVIDER + " 个模型");
        }
        List<ProviderModelItemDTO> cleaned = new ArrayList<>(rawModels.size());
        Set<String> seenIds = new LinkedHashSet<>();
        for (ProviderModelItemDTO item : rawModels) {
            if (item == null || !StringUtils.hasText(item.getId())) {
                throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "模型 ID 不能为空");
            }
            String id = item.getId().trim();
            if (id.length() > 100) {
                throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "模型 ID 长度不能超过 100 字符：" + id);
            }
            if (!seenIds.add(id)) {
                throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "模型 ID 重复：" + id);
            }
            String label = StringUtils.hasText(item.getLabel()) ? item.getLabel().trim() : id;
            if (label.length() > 80) {
                label = label.substring(0, 80);
            }
            cleaned.add(ProviderModelItemDTO.builder()
                    .id(id)
                    .label(label)
                    .supportsThinking(Boolean.TRUE.equals(item.getSupportsThinking()))
                    .build());
        }
        return cleaned;
    }

    private static ProviderModelItemDTO findModelItem(UserModelProviderPO provider, String modelId) {
        if (provider == null || provider.getModels() == null || !StringUtils.hasText(modelId)) {
            return null;
        }
        for (ProviderModelItemDTO item : provider.getModels()) {
            if (item != null && StringUtils.hasText(item.getId()) && item.getId().trim().equals(modelId)) {
                return item;
            }
        }
        return null;
    }

    private static String buildModelRef(Long providerId, String modelId) {
        return CUSTOM_REF_PREFIX + providerId + ":" + modelId;
    }

    private record ParsedModelRef(Long providerId, String modelId) {
    }

    private static ParsedModelRef parseCustomModelRef(String ref) {
        if (!StringUtils.hasText(ref) || !ref.startsWith(CUSTOM_REF_PREFIX)) {
            return null;
        }
        String rest = ref.substring(CUSTOM_REF_PREFIX.length());
        int idx = rest.indexOf(':');
        if (idx <= 0 || idx >= rest.length() - 1) {
            return null;
        }
        try {
            long providerId = Long.parseLong(rest.substring(0, idx));
            String modelId = rest.substring(idx + 1).trim();
            if (providerId <= 0L || modelId.isEmpty()) {
                return null;
            }
            return new ParsedModelRef(providerId, modelId);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String summarizeProbeError(Throwable ex) {
        Throwable root = ex;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String msg = root.getMessage();
        if (!StringUtils.hasText(msg)) {
            msg = ex.getMessage();
        }
        if (!StringUtils.hasText(msg)) {
            return root.getClass().getSimpleName();
        }
        return msg.length() > 240 ? msg.substring(0, 240) + "..." : msg;
    }
}
