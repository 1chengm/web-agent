package com.mcc.webagent.controller;

import com.mcc.webagent.common.result.Result;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.model.request.DeleteModelProviderRequest;
import com.mcc.webagent.model.request.SaveModelProviderRequest;
import com.mcc.webagent.model.request.TestModelProviderRequest;
import com.mcc.webagent.model.vo.AvailableModelsVO;
import com.mcc.webagent.model.vo.ModelProviderVO;
import com.mcc.webagent.model.vo.TestModelProviderVO;
import com.mcc.webagent.service.UserModelProviderService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 用户自定义模型供应商（BYOK）及可用模型列表 REST 控制器。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@RestController
@RequiredArgsConstructor
public class ModelProviderController {

    private final UserModelProviderService providerService;

    /**
     * 查询当前用户已配置的全部自定义模型供应商。
     */
    @GetMapping("/api/model-providers")
    public Result<List<ModelProviderVO>> listProviders() {
        return Result.ok(providerService.listProviders(UserContextUtils.requireUserId()));
    }

    /**
     * 新增或编辑自定义模型供应商。
     */
    @PostMapping("/api/model-providers/save")
    public Result<ModelProviderVO> saveProvider(@RequestBody(required = false) SaveModelProviderRequest request) {
        return Result.ok(providerService.saveProvider(UserContextUtils.requireUserId(), request));
    }

    /**
     * 删除自定义模型供应商。
     */
    @PostMapping("/api/model-providers/delete")
    public Result<Void> deleteProvider(@RequestBody(required = false) DeleteModelProviderRequest request) {
        providerService.deleteProvider(UserContextUtils.requireUserId(), request);
        return Result.ok();
    }

    /**
     * 实时探测模型供应商连通性。
     */
    @PostMapping("/api/model-providers/test")
    public Result<TestModelProviderVO> testProvider(@RequestBody(required = false) TestModelProviderRequest request) {
        return Result.ok(providerService.testProvider(UserContextUtils.requireUserId(), request));
    }

    /**
     * 查询当前用户在对话输入框中可选的全部模型（平台默认 + 已启用自定义分组）。
     */
    @GetMapping("/api/models/available")
    public Result<AvailableModelsVO> listAvailableModels() {
        return Result.ok(providerService.listAvailableModels(UserContextUtils.requireUserId()));
    }
}
