package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.enums.QuotaActionTypeEnum;
import com.mcc.webagent.common.enums.QuotaResourceEnum;
import com.mcc.webagent.common.enums.QuotaTierEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.util.BeanCopyUtils;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.UserQuotaManager;
import com.mcc.webagent.model.dto.QuotaFreezeResultDTO;
import com.mcc.webagent.model.dto.QuotaOperationDTO;
import com.mcc.webagent.model.po.UserQuotaLedgerPO;
import com.mcc.webagent.model.po.UserQuotaPO;
import com.mcc.webagent.model.vo.QuotaLedgerItemVO;
import com.mcc.webagent.model.vo.QuotaLedgerPageVO;
import com.mcc.webagent.model.vo.UserQuotaVO;
import com.mcc.webagent.service.UserQuotaService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * {@link UserQuotaService} 默认实现：
 * 严格遵循 PostgreSQL 事务安全防 {@code 25P02} 规范（{@code ON CONFLICT DO NOTHING}）
 * 与统一行锁顺序（先锁 {@code user_quota FOR UPDATE} → 再幂等插流水 → 仅 {@code inserted == true} 更新余额）。
 *
 * @author web-agent
 * @since 2026-12-23
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class UserQuotaServiceImpl implements UserQuotaService {

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;

    private final UserQuotaManager quotaManager;
    private final WebAgentProperties properties;

    /**
     * 应用启动就绪后，将配置的系统群聊服务号 {@code group-bot-user-id} 自动初始化/对齐为 {@code 0} 级无限额度。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void ensureGroupBotUnlimited() {
        Long groupBotUserId = properties.getChannel() != null
                ? properties.getChannel().getGroupBotUserId()
                : null;
        if (groupBotUserId == null || groupBotUserId <= 0L) {
            return;
        }
        try {
            UserQuotaPO existing = quotaManager.findQuota(groupBotUserId, QuotaResourceEnum.LLM_TOKEN.getCode());
            if (existing == null) {
                initAccount(groupBotUserId, QuotaResourceEnum.LLM_TOKEN, QuotaTierEnum.UNLIMITED);
                log.info("已将系统群聊服务号初始化为 0 级无限额度，userId={}", groupBotUserId);
            } else if (!Integer.valueOf(QuotaTierEnum.UNLIMITED.getCode()).equals(existing.getQuotaTier())) {
                changeTier(QuotaOperationDTO.builder()
                        .userId(groupBotUserId)
                        .resourceCode(QuotaResourceEnum.LLM_TOKEN.getCode())
                        .quotaTier(QuotaTierEnum.UNLIMITED.getCode())
                        .syncBaseline(Boolean.FALSE)
                        .remark("系统群聊服务号自动对齐为无限额度")
                        .build());
                log.info("已将系统群聊服务号对齐为 0 级无限额度，userId={}", groupBotUserId);
            }
        } catch (Exception e) {
            log.warn("初始化系统群聊服务号无限额度失败（不阻断启动），userId={}, error={}",
                    groupBotUserId, e.getMessage());
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserQuotaVO initAccount(Long userId, QuotaResourceEnum resource, QuotaTierEnum tier) {
        if (userId == null || userId <= 0L) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "userId 非法");
        }
        String resourceCode = resource != null ? resource.getCode() : QuotaResourceEnum.LLM_TOKEN.getCode();
        QuotaTierEnum effectiveTier = tier != null ? tier : QuotaTierEnum.STANDARD;
        long initialTotal = properties.getQuota().resolveTierBaseline(effectiveTier.getCode());

        ensureAccountExists(userId, resourceCode, effectiveTier, initialTotal, "账号初始化默认配额");
        UserQuotaPO quota = quotaManager.findQuota(userId, resourceCode);
        return toVO(quota);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserQuotaVO getQuota(Long userId, String resourceCode) {
        if (userId == null || userId <= 0L) {
            throw BusinessException.of(ErrorCodeEnum.UNAUTHORIZED);
        }
        String normalizedCode = QuotaResourceEnum.normalizeCode(resourceCode);
        UserQuotaPO quota = quotaManager.findQuota(userId, normalizedCode);
        if (quota == null) {
            long baseline = properties.getQuota().resolveTierBaseline(QuotaTierEnum.STANDARD.getCode());
            ensureAccountExists(userId, normalizedCode, QuotaTierEnum.STANDARD, baseline, "懒初始化默认配额");
            quota = quotaManager.findQuota(userId, normalizedCode);
        }
        return toVO(quota);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public QuotaFreezeResultDTO freeze(QuotaOperationDTO operation) {
        validateBaseOperation(operation);
        if (!StringUtils.hasText(operation.getBizNo())) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM, "freeze 操作必须提供 bizNo");
        }
        String resourceCode = QuotaResourceEnum.normalizeCode(operation.getResourceCode());
        String bizNo = operation.getBizNo().trim();

        UserQuotaLedgerPO existingLedger = quotaManager.findLedgerByBizNo(bizNo);
        if (existingLedger != null) {
            return QuotaFreezeResultDTO.builder()
                    .bypassed(false)
                    .actualFrozen(safeLong(existingLedger.getAmount()))
                    .availableAfter(safeLong(existingLedger.getAvailableAfter()))
                    .bizNo(bizNo)
                    .build();
        }

        ensureDefaultAccountExists(operation.getUserId(), resourceCode);
        UserQuotaPO quota = quotaManager.selectQuotaForUpdate(operation.getUserId(), resourceCode);
        if (quota == null) {
            throw BusinessException.of(ErrorCodeEnum.SYSTEM_ERROR, "配额账户初始化失败");
        }

        if (QuotaTierEnum.UNLIMITED.getCode() == safeInt(quota.getQuotaTier())) {
            return QuotaFreezeResultDTO.builder()
                    .bypassed(true)
                    .actualFrozen(0L)
                    .availableAfter(Long.MAX_VALUE)
                    .bizNo(bizNo)
                    .build();
        }

        long requested = operation.getAmount() != null && operation.getAmount() > 0L
                ? operation.getAmount()
                : properties.getQuota().getDefaultFreezeTokens();
        long minRequired = operation.getMinRequiredAmount() != null && operation.getMinRequiredAmount() > 0L
                ? operation.getMinRequiredAmount()
                : properties.getQuota().getMinRequiredTokens();

        long available = computeRawAvailable(quota);
        if (available < minRequired) {
            throw BusinessException.of(ErrorCodeEnum.QUOTA_INSUFFICIENT);
        }

        long actualFrozen = Math.min(requested, available);
        long availableAfter = available - actualFrozen;

        UserQuotaLedgerPO ledger = new UserQuotaLedgerPO();
        ledger.setUserId(operation.getUserId());
        ledger.setResourceCode(resourceCode);
        ledger.setBizNo(bizNo);
        ledger.setActionType(QuotaActionTypeEnum.FREEZE.getCode());
        ledger.setAmount(actualFrozen);
        ledger.setReleasedFrozen(0L);
        ledger.setAvailableAfter(availableAfter);
        ledger.setRemark(resolveRemark(operation.getRemark(), "业务预冻结"));

        boolean inserted = quotaManager.insertLedgerIgnore(ledger);
        if (!inserted) {
            UserQuotaLedgerPO winner = quotaManager.findLedgerByBizNo(bizNo);
            return QuotaFreezeResultDTO.builder()
                    .bypassed(false)
                    .actualFrozen(winner != null ? safeLong(winner.getAmount()) : actualFrozen)
                    .availableAfter(winner != null ? safeLong(winner.getAvailableAfter()) : availableAfter)
                    .bizNo(bizNo)
                    .build();
        }

        quota.setFrozenAmount(safeLong(quota.getFrozenAmount()) + actualFrozen);
        quota.setVersion(safeInt(quota.getVersion()) + 1);
        quotaManager.updateQuotaById(quota);

        return QuotaFreezeResultDTO.builder()
                .bypassed(false)
                .actualFrozen(actualFrozen)
                .availableAfter(availableAfter)
                .bizNo(bizNo)
                .build();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void settle(QuotaOperationDTO operation) {
        validateBaseOperation(operation);
        if (!StringUtils.hasText(operation.getBizNo()) || !StringUtils.hasText(operation.getFreezeBizNo())) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM, "settle 操作必须提供 bizNo 与 freezeBizNo");
        }
        String resourceCode = QuotaResourceEnum.normalizeCode(operation.getResourceCode());
        String bizNo = operation.getBizNo().trim();
        String freezeBizNo = operation.getFreezeBizNo().trim();

        if (quotaManager.findLedgerByBizNo(bizNo) != null
                || quotaManager.findLedgerByFreezeBizNo(freezeBizNo) != null) {
            return;
        }
        UserQuotaLedgerPO freezeLedger = quotaManager.findLedgerByBizNo(freezeBizNo);
        if (freezeLedger == null || !QuotaActionTypeEnum.FREEZE.getCode().equals(freezeLedger.getActionType())) {
            return;
        }

        UserQuotaPO quota = quotaManager.selectQuotaForUpdate(operation.getUserId(), resourceCode);
        if (quota == null) {
            return;
        }

        long frozenToRelease = Math.max(0L, safeLong(freezeLedger.getAmount()));
        long actualUsed = Math.max(0L, safeLong(operation.getAmount()));
        long nextFrozen = Math.max(0L, safeLong(quota.getFrozenAmount()) - frozenToRelease);
        long nextUsed = safeLong(quota.getUsedAmount()) + actualUsed;
        long availableAfter = safeLong(quota.getTotalAmount()) - nextUsed - nextFrozen;

        UserQuotaLedgerPO settleLedger = new UserQuotaLedgerPO();
        settleLedger.setUserId(operation.getUserId());
        settleLedger.setResourceCode(resourceCode);
        settleLedger.setBizNo(bizNo);
        settleLedger.setFreezeBizNo(freezeBizNo);
        settleLedger.setActionType(QuotaActionTypeEnum.SETTLE.getCode());
        settleLedger.setAmount(actualUsed);
        settleLedger.setReleasedFrozen(frozenToRelease);
        settleLedger.setAvailableAfter(availableAfter);
        settleLedger.setRemark(resolveRemark(operation.getRemark(), "业务终态结算"));

        if (!quotaManager.insertLedgerIgnore(settleLedger)) {
            return;
        }

        quota.setFrozenAmount(nextFrozen);
        quota.setUsedAmount(nextUsed);
        quota.setVersion(safeInt(quota.getVersion()) + 1);
        quotaManager.updateQuotaById(quota);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void release(QuotaOperationDTO operation) {
        validateBaseOperation(operation);
        if (!StringUtils.hasText(operation.getFreezeBizNo())) {
            throw BusinessException.of(ErrorCodeEnum.MISSING_PARAM, "release 操作必须提供 freezeBizNo");
        }
        String resourceCode = QuotaResourceEnum.normalizeCode(operation.getResourceCode());
        String freezeBizNo = operation.getFreezeBizNo().trim();
        String bizNo = StringUtils.hasText(operation.getBizNo())
                ? operation.getBizNo().trim()
                : "RELEASE:" + freezeBizNo;

        if (quotaManager.findLedgerByBizNo(bizNo) != null
                || quotaManager.findLedgerByFreezeBizNo(freezeBizNo) != null) {
            return;
        }
        UserQuotaLedgerPO freezeLedger = quotaManager.findLedgerByBizNo(freezeBizNo);
        if (freezeLedger == null || !QuotaActionTypeEnum.FREEZE.getCode().equals(freezeLedger.getActionType())) {
            return;
        }

        UserQuotaPO quota = quotaManager.selectQuotaForUpdate(operation.getUserId(), resourceCode);
        if (quota == null) {
            return;
        }

        long frozenToRelease = Math.max(0L, safeLong(freezeLedger.getAmount()));
        long nextFrozen = Math.max(0L, safeLong(quota.getFrozenAmount()) - frozenToRelease);
        long availableAfter = safeLong(quota.getTotalAmount()) - safeLong(quota.getUsedAmount()) - nextFrozen;

        UserQuotaLedgerPO releaseLedger = new UserQuotaLedgerPO();
        releaseLedger.setUserId(operation.getUserId());
        releaseLedger.setResourceCode(resourceCode);
        releaseLedger.setBizNo(bizNo);
        releaseLedger.setFreezeBizNo(freezeBizNo);
        releaseLedger.setActionType(QuotaActionTypeEnum.RELEASE.getCode());
        releaseLedger.setAmount(frozenToRelease);
        releaseLedger.setReleasedFrozen(frozenToRelease);
        releaseLedger.setAvailableAfter(availableAfter);
        releaseLedger.setRemark(resolveRemark(operation.getRemark(), "异常/零消耗释放预冻结"));

        if (!quotaManager.insertLedgerIgnore(releaseLedger)) {
            return;
        }

        quota.setFrozenAmount(nextFrozen);
        quota.setVersion(safeInt(quota.getVersion()) + 1);
        quotaManager.updateQuotaById(quota);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserQuotaVO grant(QuotaOperationDTO operation) {
        validateBaseOperation(operation);
        if (operation.getAmount() == null || operation.getAmount() == 0L) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "调整配额数额不能为 0");
        }
        String resourceCode = QuotaResourceEnum.normalizeCode(operation.getResourceCode());
        long delta = operation.getAmount();
        QuotaActionTypeEnum actionType = delta > 0L ? QuotaActionTypeEnum.GRANT : QuotaActionTypeEnum.ADJUST;
        String bizNo = StringUtils.hasText(operation.getBizNo())
                ? operation.getBizNo().trim()
                : actionType.getCode() + ":" + resourceCode + ":u:" + operation.getUserId() + ":"
                        + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        ensureDefaultAccountExists(operation.getUserId(), resourceCode);
        UserQuotaPO quota = quotaManager.selectQuotaForUpdate(operation.getUserId(), resourceCode);
        if (quota == null) {
            throw BusinessException.of(ErrorCodeEnum.SYSTEM_ERROR, "配额账户初始化失败");
        }

        if (quotaManager.findLedgerByBizNo(bizNo) != null) {
            return toVO(quota);
        }

        long currentTotal = safeLong(quota.getTotalAmount());
        long nextTotal = Math.max(0L, currentTotal + delta);
        long effectiveDelta = nextTotal - currentTotal;
        long availableAfter = nextTotal - safeLong(quota.getUsedAmount()) - safeLong(quota.getFrozenAmount());

        UserQuotaLedgerPO ledger = new UserQuotaLedgerPO();
        ledger.setUserId(operation.getUserId());
        ledger.setResourceCode(resourceCode);
        ledger.setBizNo(bizNo);
        ledger.setActionType(actionType.getCode());
        ledger.setAmount(effectiveDelta);
        ledger.setReleasedFrozen(0L);
        ledger.setAvailableAfter(availableAfter);
        ledger.setRemark(resolveRemark(operation.getRemark(), delta > 0L ? "配额赠送" : "配额手动扣减"));

        if (!quotaManager.insertLedgerIgnore(ledger)) {
            return toVO(quota);
        }

        quota.setTotalAmount(nextTotal);
        quota.setVersion(safeInt(quota.getVersion()) + 1);
        quotaManager.updateQuotaById(quota);
        return toVO(quota);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserQuotaVO changeTier(QuotaOperationDTO operation) {
        validateBaseOperation(operation);
        QuotaTierEnum targetTier = QuotaTierEnum.fromCode(operation.getQuotaTier())
                .orElseThrow(() -> BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "不支持的配额等级，仅允许 0 / 1 / 2"));
        String resourceCode = QuotaResourceEnum.normalizeCode(operation.getResourceCode());

        ensureDefaultAccountExists(operation.getUserId(), resourceCode);
        UserQuotaPO quota = quotaManager.selectQuotaForUpdate(operation.getUserId(), resourceCode);
        if (quota == null) {
            throw BusinessException.of(ErrorCodeEnum.SYSTEM_ERROR, "配额账户初始化失败");
        }

        boolean syncBaseline = !Boolean.FALSE.equals(operation.getSyncBaseline());
        long currentTotal = safeLong(quota.getTotalAmount());
        long nextTotal = currentTotal;
        long grantDelta = 0L;

        if (!targetTier.isUnlimited() && syncBaseline) {
            long targetBaseline = properties.getQuota().resolveTierBaseline(targetTier.getCode());
            if (targetBaseline > currentTotal) {
                grantDelta = targetBaseline - currentTotal;
                nextTotal = targetBaseline;
            }
        }

        boolean tierChanged = !Integer.valueOf(targetTier.getCode()).equals(quota.getQuotaTier());
        if (grantDelta > 0L) {
            String bizNo = StringUtils.hasText(operation.getBizNo())
                    ? operation.getBizNo().trim()
                    : "TIER:" + resourceCode + ":u:" + operation.getUserId() + ":"
                            + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            long availableAfter = nextTotal - safeLong(quota.getUsedAmount()) - safeLong(quota.getFrozenAmount());
            UserQuotaLedgerPO ledger = new UserQuotaLedgerPO();
            ledger.setUserId(operation.getUserId());
            ledger.setResourceCode(resourceCode);
            ledger.setBizNo(bizNo);
            ledger.setActionType(QuotaActionTypeEnum.GRANT.getCode());
            ledger.setAmount(grantDelta);
            ledger.setReleasedFrozen(0L);
            ledger.setAvailableAfter(availableAfter);
            ledger.setRemark(resolveRemark(operation.getRemark(), "调整配额等级至 " + targetTier.getLabel() + " 自动补齐基线"));
            if (quotaManager.insertLedgerIgnore(ledger)) {
                quota.setTotalAmount(nextTotal);
            }
        }

        if (tierChanged || grantDelta > 0L) {
            quota.setQuotaTier(targetTier.getCode());
            quota.setVersion(safeInt(quota.getVersion()) + 1);
            quotaManager.updateQuotaById(quota);
        }
        return toVO(quota);
    }

    @Override
    public QuotaLedgerPageVO listLedger(Long userId, String resourceCode, Integer page, Integer size) {
        return listLedger(userId, resourceCode, page, size, true);
    }

    @Override
    public QuotaLedgerPageVO listLedger(
            Long userId, String resourceCode, Integer page, Integer size, boolean includeFreeze) {
        if (userId == null || userId <= 0L) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "userId 非法");
        }
        String normalizedCode = QuotaResourceEnum.normalizeCode(resourceCode);
        int safePage = page != null && page > 0 ? page : 1;
        int safeSize = size != null && size > 0 ? Math.min(size, MAX_PAGE_SIZE) : DEFAULT_PAGE_SIZE;
        List<String> excludedActions = includeFreeze
                ? List.of()
                : List.of(QuotaActionTypeEnum.FREEZE.getCode(), QuotaActionTypeEnum.RELEASE.getCode());

        long total = quotaManager.countLedgers(userId, normalizedCode, excludedActions);
        List<UserQuotaLedgerPO> rows = total > 0L
                ? quotaManager.listLedgersPage(userId, normalizedCode, excludedActions, safePage, safeSize)
                : List.of();
        List<QuotaLedgerItemVO> items = rows.stream()
                .map(row -> BeanCopyUtils.copy(row, QuotaLedgerItemVO::new))
                .toList();

        return QuotaLedgerPageVO.builder()
                .items(items)
                .total(total)
                .page(safePage)
                .size(safeSize)
                .build();
    }

    @Override
    public int releaseStaleFreezes(Duration olderThan) {
        // 预留扩展点：后期对接 XXL-JOB 定时巡检超期未关闭冻结，本期仅依赖 finally 结算与启动孤儿自愈
        return 0;
    }

    /**
     * 供用户管理等跨服务场景复用，将 {@link UserQuotaPO} 映射为 {@link UserQuotaVO}。
     */
    public UserQuotaVO toVO(UserQuotaPO po) {
        if (po == null) {
            return null;
        }
        QuotaTierEnum tier = QuotaTierEnum.fromCodeOrDefault(po.getQuotaTier());
        long total = safeLong(po.getTotalAmount());
        long frozen = safeLong(po.getFrozenAmount());
        long used = safeLong(po.getUsedAmount());
        long available = tier.isUnlimited() ? 0L : Math.max(0L, total - frozen - used);

        return UserQuotaVO.builder()
                .userId(po.getUserId())
                .resourceCode(po.getResourceCode())
                .quotaTier(tier.getCode())
                .quotaTierLabel(tier.getLabel())
                .unlimited(tier.isUnlimited())
                .totalAmount(total)
                .frozenAmount(frozen)
                .usedAmount(used)
                .availableAmount(available)
                .cacheReadDiscount(properties.getQuota().getCacheReadDiscount())
                .updatedAt(po.getUpdatedAt())
                .build();
    }

    private void ensureDefaultAccountExists(Long userId, String resourceCode) {
        long baseline = properties.getQuota().resolveTierBaseline(QuotaTierEnum.STANDARD.getCode());
        ensureAccountExists(userId, resourceCode, QuotaTierEnum.STANDARD, baseline, "系统自动初始化默认配额");
    }

    private void ensureAccountExists(
            Long userId, String resourceCode, QuotaTierEnum tier, long initialTotal, String initRemark) {
        UserQuotaPO po = new UserQuotaPO();
        po.setUserId(userId);
        po.setResourceCode(resourceCode);
        po.setQuotaTier(tier.getCode());
        po.setTotalAmount(Math.max(0L, initialTotal));
        po.setFrozenAmount(0L);
        po.setUsedAmount(0L);
        po.setVersion(0);

        boolean inserted = quotaManager.insertQuotaIgnore(po);
        if (inserted && initialTotal > 0L) {
            UserQuotaLedgerPO initLedger = new UserQuotaLedgerPO();
            initLedger.setUserId(userId);
            initLedger.setResourceCode(resourceCode);
            initLedger.setBizNo("INIT:" + resourceCode + ":u:" + userId);
            initLedger.setActionType(QuotaActionTypeEnum.GRANT.getCode());
            initLedger.setAmount(initialTotal);
            initLedger.setReleasedFrozen(0L);
            initLedger.setAvailableAfter(initialTotal);
            initLedger.setRemark(initRemark);
            quotaManager.insertLedgerIgnore(initLedger);
        }
    }

    private static void validateBaseOperation(QuotaOperationDTO operation) {
        if (operation == null || operation.getUserId() == null || operation.getUserId() <= 0L) {
            throw BusinessException.of(ErrorCodeEnum.INVALID_PARAM, "配额操作缺少有效 userId");
        }
    }

    private static long computeRawAvailable(UserQuotaPO quota) {
        return safeLong(quota.getTotalAmount())
                - safeLong(quota.getUsedAmount())
                - safeLong(quota.getFrozenAmount());
    }

    private static long safeLong(Long val) {
        return val != null ? val : 0L;
    }

    private static int safeInt(Integer val) {
        return val != null ? val : 0;
    }

    private static String resolveRemark(String raw, String fallback) {
        if (StringUtils.hasText(raw)) {
            String trimmed = raw.trim();
            return trimmed.length() > 255 ? trimmed.substring(0, 255) : trimmed;
        }
        return fallback;
    }
}
