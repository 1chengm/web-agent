import { apiRequest } from './client';
import type { QuotaLedgerPage, QuotaOperationPayload, UserQuota } from '@/types/quota';

/** 查询当前登录用户配额余额与等级（默认 LLM_TOKEN）。 */
export async function fetchMyQuota(resourceCode = 'LLM_TOKEN'): Promise<UserQuota> {
  return apiRequest<UserQuota>(
    `/api/quotas/me?resourceCode=${encodeURIComponent(resourceCode)}`,
    { method: 'GET' },
  );
}

/** 分页查询当前登录用户的配额变动流水。 */
export async function fetchMyQuotaLedger(
  page = 1,
  size = 20,
  resourceCode = 'LLM_TOKEN',
): Promise<QuotaLedgerPage> {
  const qs = new URLSearchParams({
    resourceCode,
    page: String(page),
    size: String(size),
  });
  return apiRequest<QuotaLedgerPage>(`/api/quotas/me/ledger?${qs.toString()}`, {
    method: 'GET',
  });
}

/** 调整目标用户配额等级（受 AdminRoleInterceptor 守卫）。 */
export async function changeUserQuotaTier(payload: QuotaOperationPayload): Promise<UserQuota> {
  return apiRequest<UserQuota>('/api/quotas/tier', {
    method: 'POST',
    body: payload,
  });
}

/** 手动赠送或扣减目标用户配额（受 AdminRoleInterceptor 守卫）。 */
export async function grantUserQuota(payload: QuotaOperationPayload): Promise<UserQuota> {
  return apiRequest<UserQuota>('/api/quotas/grant', {
    method: 'POST',
    body: payload,
  });
}

/** 查看指定用户的配额变动流水（受 AdminRoleInterceptor 守卫）。 */
export async function fetchUserQuotaLedger(
  userId: number,
  page = 1,
  size = 20,
  resourceCode = 'LLM_TOKEN',
): Promise<QuotaLedgerPage> {
  const qs = new URLSearchParams({
    userId: String(userId),
    resourceCode,
    page: String(page),
    size: String(size),
  });
  return apiRequest<QuotaLedgerPage>(`/api/quotas/ledger?${qs.toString()}`, {
    method: 'GET',
  });
}
