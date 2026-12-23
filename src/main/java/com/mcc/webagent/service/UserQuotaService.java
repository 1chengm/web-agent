package com.mcc.webagent.service;

import com.mcc.webagent.common.enums.QuotaResourceEnum;
import com.mcc.webagent.common.enums.QuotaTierEnum;
import com.mcc.webagent.model.dto.QuotaFreezeResultDTO;
import com.mcc.webagent.model.dto.QuotaOperationDTO;
import com.mcc.webagent.model.vo.QuotaLedgerPageVO;
import com.mcc.webagent.model.vo.UserQuotaVO;

import java.time.Duration;

/**
 * 通用用户资源配额领域服务接口（与具体业务场景解耦，全操作收敛为 {@link QuotaOperationDTO}）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
public interface UserQuotaService {

    /**
     * 幂等初始化用户资源配额账户及初始发放流水。
     */
    UserQuotaVO initAccount(Long userId, QuotaResourceEnum resource, QuotaTierEnum tier);

    /**
     * 查询用户指定资源配额账户（不存在时按默认普通等级懒初始化）。
     */
    UserQuotaVO getQuota(Long userId, String resourceCode);

    /**
     * 预冻结配额（支持 0 级无限旁路、残额兜底与 {@code bizNo} 幂等）。
     */
    QuotaFreezeResultDTO freeze(QuotaOperationDTO operation);

    /**
     * 终态结算配额（释放对应原冻结并扣减真实消耗，多退少补，支持 {@code bizNo} 与 {@code freezeBizNo} 双重幂等）。
     */
    void settle(QuotaOperationDTO operation);

    /**
     * 异常或零消耗场景全额释放对应原冻结额度（幂等）。
     */
    void release(QuotaOperationDTO operation);

    /**
     * 发放或手动调整配额（{@code amount > 0} 为 {@code GRANT}，{@code amount < 0} 为 {@code ADJUST}）。
     */
    UserQuotaVO grant(QuotaOperationDTO operation);

    /**
     * 调整用户配额等级（升级默认自动补齐新等级基线且不倒扣超额，降级仅改等级不倒扣）。
     */
    UserQuotaVO changeTier(QuotaOperationDTO operation);

    /**
     * 分页查询用户配额变动流水账本（含全部动作，供管理审计使用）。
     */
    QuotaLedgerPageVO listLedger(Long userId, String resourceCode, Integer page, Integer size);

    /**
     * 分页查询用户配额变动流水账本，支持按 {@code includeFreeze} 控制是否隐藏内部预冻结/解冻流水。
     */
    QuotaLedgerPageVO listLedger(Long userId, String resourceCode, Integer page, Integer size, boolean includeFreeze);

    /**
     * 预留扩展位：供后续对接 XXL-JOB 定时巡检并释放超期未关闭冻结（本期不挂定时调度）。
     */
    int releaseStaleFreezes(Duration olderThan);
}
