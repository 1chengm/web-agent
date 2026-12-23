package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.QuotaActionTypeEnum;
import com.mcc.webagent.common.enums.QuotaResourceEnum;
import com.mcc.webagent.common.enums.QuotaTierEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.QuotaBillingUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.UserQuotaManager;
import com.mcc.webagent.model.dto.QuotaFreezeResultDTO;
import com.mcc.webagent.model.dto.QuotaOperationDTO;
import com.mcc.webagent.model.po.UserQuotaLedgerPO;
import com.mcc.webagent.model.po.UserQuotaPO;
import com.mcc.webagent.model.vo.UserQuotaVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link UserQuotaServiceImpl} 核心配额状态机与幂等事务单元测试：
 * 覆盖注册初始化、50K 固定预冻结、残额兜底、不足 1K 拦截、0 级无限旁路、
 * 0.2x 缓存折扣结算多退少补、轻穿仓、bizNo/freezeBizNo 幂等防重、异常释放与升/降级基线规则。
 */
class UserQuotaServiceImplTest {

    private Map<String, UserQuotaPO> quotaStore;
    private Map<String, UserQuotaLedgerPO> ledgerByBizNo;
    private Map<String, UserQuotaLedgerPO> ledgerByFreezeBizNo;
    private UserQuotaManager manager;
    private UserQuotaServiceImpl quotaService;

    @BeforeEach
    void setUp() {
        quotaStore = new HashMap<>();
        ledgerByBizNo = new HashMap<>();
        ledgerByFreezeBizNo = new HashMap<>();

        manager = Mockito.mock(UserQuotaManager.class);
        when(manager.findQuota(anyLong(), anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0) + ":" + inv.getArgument(1);
            return quotaStore.get(key);
        });
        when(manager.selectQuotaForUpdate(anyLong(), anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0) + ":" + inv.getArgument(1);
            return quotaStore.get(key);
        });
        when(manager.insertQuotaIgnore(any())).thenAnswer(inv -> {
            UserQuotaPO po = inv.getArgument(0);
            String key = po.getUserId() + ":" + po.getResourceCode();
            if (quotaStore.containsKey(key)) {
                return false;
            }
            quotaStore.put(key, po);
            return true;
        });
        doAnswer(inv -> {
            UserQuotaPO po = inv.getArgument(0);
            quotaStore.put(po.getUserId() + ":" + po.getResourceCode(), po);
            return null;
        }).when(manager).updateQuotaById(any());

        when(manager.findLedgerByBizNo(anyString())).thenAnswer(inv -> ledgerByBizNo.get(inv.getArgument(0)));
        when(manager.findLedgerByFreezeBizNo(anyString()))
                .thenAnswer(inv -> ledgerByFreezeBizNo.get(inv.getArgument(0)));
        when(manager.insertLedgerIgnore(any())).thenAnswer(inv -> {
            UserQuotaLedgerPO po = inv.getArgument(0);
            if (ledgerByBizNo.containsKey(po.getBizNo())) {
                return false;
            }
            if (po.getFreezeBizNo() != null && ledgerByFreezeBizNo.containsKey(po.getFreezeBizNo())) {
                return false;
            }
            ledgerByBizNo.put(po.getBizNo(), po);
            if (po.getFreezeBizNo() != null) {
                ledgerByFreezeBizNo.put(po.getFreezeBizNo(), po);
            }
            return true;
        });

        WebAgentProperties props = new WebAgentProperties();
        quotaService = new UserQuotaServiceImpl(manager, props);
    }

    @Test
    void initAccountGrants5MAndSupportsIdempotentFreezeSettleWithCacheDiscount() {
        UserQuotaVO init = quotaService.initAccount(10L, QuotaResourceEnum.LLM_TOKEN, QuotaTierEnum.STANDARD);
        assertThat(init.getTotalAmount()).isEqualTo(5_000_000L);
        assertThat(init.getAvailableAmount()).isEqualTo(5_000_000L);
        assertThat(init.getQuotaTier()).isEqualTo(1);
        assertThat(init.getUnlimited()).isFalse();

        // 50K 固定预冻结
        QuotaOperationDTO freezeOp = QuotaOperationDTO.builder()
                .userId(10L)
                .bizNo("FREEZE:TURN:101")
                .amount(50_000L)
                .build();
        QuotaFreezeResultDTO freezeRes = quotaService.freeze(freezeOp);
        assertThat(freezeRes.isBypassed()).isFalse();
        assertThat(freezeRes.getActualFrozen()).isEqualTo(50_000L);
        assertThat(freezeRes.getAvailableAfter()).isEqualTo(4_950_000L);

        // 重复 freeze 幂等不重复冻结
        QuotaFreezeResultDTO dupFreeze = quotaService.freeze(freezeOp);
        assertThat(dupFreeze.getActualFrozen()).isEqualTo(50_000L);
        assertThat(quotaService.getQuota(10L, null).getFrozenAmount()).isEqualTo(50_000L);

        // 0.2x 缓存折扣计费：prompt=20_000 (cached=10_000) + completion=2_000 => 10_000 + 2_000 + 2_000 = 14_000
        long billed = QuotaBillingUtils.calculateBilledTokens(20_000, 10_000, 2_000, 0.2d);
        assertThat(billed).isEqualTo(14_000L);

        QuotaOperationDTO settleOp = QuotaOperationDTO.builder()
                .userId(10L)
                .bizNo("SETTLE:TURN:101")
                .freezeBizNo("FREEZE:TURN:101")
                .amount(billed)
                .build();
        quotaService.settle(settleOp);

        UserQuotaVO afterSettle = quotaService.getQuota(10L, null);
        assertThat(afterSettle.getFrozenAmount()).isZero();
        assertThat(afterSettle.getUsedAmount()).isEqualTo(14_000L);
        assertThat(afterSettle.getAvailableAmount()).isEqualTo(4_986_000L);

        // 重复 settle 与迟到 release 均被 freezeBizNo 唯一索引幂等吞掉
        quotaService.settle(settleOp);
        quotaService.release(QuotaOperationDTO.builder()
                .userId(10L)
                .bizNo("RELEASE:TURN:101")
                .freezeBizNo("FREEZE:TURN:101")
                .build());
        assertThat(quotaService.getQuota(10L, null).getUsedAmount()).isEqualTo(14_000L);
    }

    @Test
    void tailBalanceFallbackAndInsufficientThresholdEnforcement() {
        quotaService.initAccount(20L, QuotaResourceEnum.LLM_TOKEN, QuotaTierEnum.STANDARD);
        // 扣减至仅剩 8_000
        quotaService.grant(QuotaOperationDTO.builder()
                .userId(20L)
                .amount(-4_992_000L)
                .remark("测试残额兜底")
                .build());

        // 余额 8K < 50K 但 >= 1K：残额兜底冻结 8K
        QuotaFreezeResultDTO tailFreeze = quotaService.freeze(QuotaOperationDTO.builder()
                .userId(20L)
                .bizNo("FREEZE:TURN:201")
                .amount(50_000L)
                .build());
        assertThat(tailFreeze.getActualFrozen()).isEqualTo(8_000L);
        assertThat(tailFreeze.getAvailableAfter()).isZero();

        // 并发第二轮余额 0 < 1K：抛出 402 QUOTA_INSUFFICIENT
        assertThatThrownBy(() -> quotaService.freeze(QuotaOperationDTO.builder()
                .userId(20L)
                .bizNo("FREEZE:TURN:202")
                .amount(50_000L)
                .build()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCodeEnum.QUOTA_INSUFFICIENT);

        // 异常释放后恢复 8K
        quotaService.release(QuotaOperationDTO.builder()
                .userId(20L)
                .bizNo("RELEASE:TURN:201")
                .freezeBizNo("FREEZE:TURN:201")
                .build());
        assertThat(quotaService.getQuota(20L, null).getAvailableAmount()).isEqualTo(8_000L);
    }

    @Test
    void unlimitedTierBypassesFreezeAndChangeTierUpgradesBaselineWithoutClawback() {
        quotaService.initAccount(30L, QuotaResourceEnum.LLM_TOKEN, QuotaTierEnum.UNLIMITED);
        QuotaFreezeResultDTO res = quotaService.freeze(QuotaOperationDTO.builder()
                .userId(30L)
                .bizNo("FREEZE:TURN:301")
                .amount(50_000L)
                .build());
        assertThat(res.isBypassed()).isTrue();
        assertThat(res.getActualFrozen()).isZero();

        // 0 -> 1 级（当前 total=0，自动补齐 5M 基线）
        UserQuotaVO std = quotaService.changeTier(QuotaOperationDTO.builder()
                .userId(30L)
                .quotaTier(QuotaTierEnum.STANDARD.getCode())
                .syncBaseline(Boolean.TRUE)
                .build());
        assertThat(std.getQuotaTier()).isEqualTo(1);
        assertThat(std.getTotalAmount()).isEqualTo(5_000_000L);

        // 1 -> 2 级（自动补齐至 50M）
        UserQuotaVO pro = quotaService.changeTier(QuotaOperationDTO.builder()
                .userId(30L)
                .quotaTier(QuotaTierEnum.PRO.getCode())
                .syncBaseline(Boolean.TRUE)
                .build());
        assertThat(pro.getQuotaTier()).isEqualTo(2);
        assertThat(pro.getTotalAmount()).isEqualTo(50_000_000L);

        // 2 -> 1 级降级绝不倒扣已有 50M 额度
        UserQuotaVO downgraded = quotaService.changeTier(QuotaOperationDTO.builder()
                .userId(30L)
                .quotaTier(QuotaTierEnum.STANDARD.getCode())
                .syncBaseline(Boolean.TRUE)
                .build());
        assertThat(downgraded.getQuotaTier()).isEqualTo(1);
        assertThat(downgraded.getTotalAmount()).isEqualTo(50_000_000L);
    }

    @Test
    void listLedgerExcludesFreezeAndReleaseWhenIncludeFreezeIsFalse() {
        when(manager.countLedgers(eq(10L), eq(QuotaResourceEnum.LLM_TOKEN.getCode()), any())).thenReturn(2L);
        when(manager.listLedgersPage(eq(10L), eq(QuotaResourceEnum.LLM_TOKEN.getCode()), any(), anyInt(), anyInt()))
                .thenReturn(List.of());

        quotaService.listLedger(10L, null, 1, 20, false);

        List<String> expectedExcluded = List.of(
                QuotaActionTypeEnum.FREEZE.name(),
                QuotaActionTypeEnum.RELEASE.name());
        verify(manager).countLedgers(10L, QuotaResourceEnum.LLM_TOKEN.getCode(), expectedExcluded);
        verify(manager).listLedgersPage(10L, QuotaResourceEnum.LLM_TOKEN.getCode(), expectedExcluded, 1, 20);
    }
}
