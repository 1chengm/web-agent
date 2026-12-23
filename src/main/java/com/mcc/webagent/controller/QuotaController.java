package com.mcc.webagent.controller;

import com.mcc.webagent.common.result.Result;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.model.dto.QuotaOperationDTO;
import com.mcc.webagent.model.vo.QuotaLedgerPageVO;
import com.mcc.webagent.model.vo.UserQuotaVO;
import com.mcc.webagent.service.UserQuotaService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 通用资源配额 REST 控制器（去 {@code Admin} 前缀，管理类路由统一由 {@code WebMvcConfig} 中 {@code AdminRoleInterceptor} 守卫）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@RestController
@RequestMapping("/api/quotas")
@RequiredArgsConstructor
public class QuotaController {

    private final UserQuotaService userQuotaService;

    /**
     * 查询当前登录用户指定资源的配额账户（默认 {@code LLM_TOKEN}）。
     */
    @GetMapping("/me")
    public Result<UserQuotaVO> getMyQuota(@RequestParam(required = false) String resourceCode) {
        return Result.ok(userQuotaService.getQuota(UserContextUtils.requireUserId(), resourceCode));
    }

    /**
     * 分页查询当前登录用户的配额变动流水（隐藏内部预冻结/释放，仅展示用户可感知的发放/扣减/调整）。
     */
    @GetMapping("/me/ledger")
    public Result<QuotaLedgerPageVO> listMyLedger(
            @RequestParam(required = false) String resourceCode,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return Result.ok(userQuotaService.listLedger(
                UserContextUtils.requireUserId(), resourceCode, page, size, false));
    }

    /**
     * 调整目标用户的配额等级（受 {@code AdminRoleInterceptor} 守卫）。
     */
    @PostMapping("/tier")
    public Result<UserQuotaVO> changeTier(@RequestBody(required = false) QuotaOperationDTO request) {
        return Result.ok(userQuotaService.changeTier(request));
    }

    /**
     * 手动赠送或扣减目标用户配额（受 {@code AdminRoleInterceptor} 守卫）。
     */
    @PostMapping("/grant")
    public Result<UserQuotaVO> grantQuota(@RequestBody(required = false) QuotaOperationDTO request) {
        return Result.ok(userQuotaService.grant(request));
    }

    /**
     * 分页查看指定用户的配额变动流水（受 {@code AdminRoleInterceptor} 守卫）。
     */
    @GetMapping("/ledger")
    public Result<QuotaLedgerPageVO> listUserLedger(
            @RequestParam Long userId,
            @RequestParam(required = false) String resourceCode,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return Result.ok(userQuotaService.listLedger(userId, resourceCode, page, size));
    }
}
