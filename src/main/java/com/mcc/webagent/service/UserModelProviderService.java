package com.mcc.webagent.service;

import com.mcc.webagent.agent.model.ModelFactory;
import com.mcc.webagent.common.enums.ModelSlotEnum;
import com.mcc.webagent.model.request.DeleteModelProviderRequest;
import com.mcc.webagent.model.request.SaveModelProviderRequest;
import com.mcc.webagent.model.request.TestModelProviderRequest;
import com.mcc.webagent.model.vo.AvailableModelsVO;
import com.mcc.webagent.model.vo.ModelProviderVO;
import com.mcc.webagent.model.vo.TestModelProviderVO;

import java.util.List;
import java.util.Optional;

/**
 * 用户自定义模型供应商（BYOK）管理与动态模型解析业务服务接口。
 *
 * @author web-agent
 * @since 2026-12-23
 */
public interface UserModelProviderService {

    /**
     * 查询当前用户配置的所有自定义模型供应商（API Key 仅返回脱敏摘要）。
     */
    List<ModelProviderVO> listProviders(Long userId);

    /**
     * 新增或编辑自定义模型供应商（强制公网 HTTPS + SSRF 校验 + AES-256-GCM 加密）。
     */
    ModelProviderVO saveProvider(Long userId, SaveModelProviderRequest request);

    /**
     * 逻辑删除自定义模型供应商，并自动重置指向该供应商的用户默认模型偏好。
     */
    void deleteProvider(Long userId, DeleteModelProviderRequest request);

    /**
     * 实时探测自定义模型供应商连通性（支持已保存供应商或未保存表单）。
     */
    TestModelProviderVO testProvider(Long userId, TestModelProviderRequest request);

    /**
     * 查询当前用户在对话输入框中可选的全部模型（平台默认 + 已启用自定义供应商分组）。
     */
    AvailableModelsVO listAvailableModels(Long userId);

    /**
     * 校验 {@code modelRef} 是否合法且归属当前用户（{@code "platform"} 或空串视为平台默认并规范化为 {@code null}）。
     */
    String validateAndNormalizeModelRef(Long userId, String modelRef);

    /**
     * 按优先级（请求显式 {@code requestedModelRef} → 用户默认 {@code userDefaultModelRef} → 平台槽位 {@code defaultSlot}）
     * 解析本轮实际执行的 {@link ModelFactory.ResolvedModel}；若指定自定义模型已失效或未启用，则安全回退平台默认模型。
     */
    Optional<ModelFactory.ResolvedModel> resolveForTurn(
            Long userId,
            ModelSlotEnum defaultSlot,
            String requestedModelRef,
            String userDefaultModelRef);
}
