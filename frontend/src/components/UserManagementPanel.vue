<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import {
  AlertCircle,
  Ban,
  CheckCircle2,
  Coins,
  Loader2,
  ReceiptText,
  RefreshCw,
  Search,
  Shield,
  SlidersHorizontal,
  UserCheck,
  X,
} from 'lucide-vue-next';
import { ApiError } from '@/api/client';
import * as quotaApi from '@/api/quota';
import * as userApi from '@/api/user';
import { useAuthStore } from '@/stores/auth';
import type { QuotaLedgerItem, UserSummary } from '@/types/quota';
import { formatCompactTokens, formatExactTokens } from '@/utils/telemetry';

const props = defineProps<{
  active: boolean;
}>();

const authStore = useAuthStore();

const keyword = ref('');
const tierFilter = ref<string>('all');
const statusFilter = ref<string>('all');
const page = ref(1);
const pageSize = 15;
const total = ref(0);
const users = ref<UserSummary[]>([]);
const loading = ref(false);
const loadedOnce = ref(false);
const errorMessage = ref<string | null>(null);
const noticeMessage = ref<string | null>(null);

// Inline Action Panels (Tier / Grant / Ledger)
const tierTarget = ref<UserSummary | null>(null);
const tierSelection = ref<number>(1);
const tierSyncBaseline = ref(true);
const tierRemark = ref('');
const tierSaving = ref(false);

const grantTarget = ref<UserSummary | null>(null);
const grantAmount = ref<string>('5000000');
const grantRemark = ref('');
const grantSaving = ref(false);

const ledgerTarget = ref<UserSummary | null>(null);
const ledgerItems = ref<QuotaLedgerItem[]>([]);
const ledgerTotal = ref(0);
const ledgerPage = ref(1);
const ledgerLoading = ref(false);

const statusUpdatingId = ref<number | null>(null);

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / pageSize)));
const ledgerTotalPages = computed(() => Math.max(1, Math.ceil(ledgerTotal.value / 15)));

const GRANT_PRESETS = [
  { label: '+1M', value: 1_000_000 },
  { label: '+5M', value: 5_000_000 },
  { label: '+10M', value: 10_000_000 },
  { label: '+50M', value: 50_000_000 },
  { label: '-1M', value: -1_000_000 },
];

function describeError(err: unknown, fallback: string): string {
  if (err instanceof ApiError || err instanceof Error) return err.message;
  return fallback;
}

async function loadUsers(targetPage = page.value): Promise<void> {
  loading.value = true;
  errorMessage.value = null;
  try {
    const res = await userApi.listUsers({
      q: keyword.value.trim() || undefined,
      tier: tierFilter.value === 'all' ? null : Number(tierFilter.value),
      status: statusFilter.value === 'all' ? null : Number(statusFilter.value),
      page: targetPage,
      size: pageSize,
    });
    users.value = res.items ?? [];
    total.value = res.total ?? 0;
    page.value = res.page ?? targetPage;
    loadedOnce.value = true;
  } catch (err) {
    errorMessage.value = describeError(err, '加载用户列表失败');
  } finally {
    loading.value = false;
  }
}

watch(
  () => props.active,
  (isActive) => {
    if (isActive && !loadedOnce.value && !loading.value) {
      void loadUsers(1);
    }
  },
  { immediate: true },
);

function handleSearch(): void {
  void loadUsers(1);
}

function openTierEditor(u: UserSummary): void {
  grantTarget.value = null;
  ledgerTarget.value = null;
  tierTarget.value = u;
  tierSelection.value = u.quotaTier;
  tierSyncBaseline.value = true;
  tierRemark.value = '';
  errorMessage.value = null;
  noticeMessage.value = null;
}

async function handleSaveTier(): Promise<void> {
  if (!tierTarget.value || tierSaving.value) return;
  tierSaving.value = true;
  errorMessage.value = null;
  noticeMessage.value = null;
  try {
    const updated = await quotaApi.changeUserQuotaTier({
      userId: tierTarget.value.id,
      quotaTier: tierSelection.value,
      syncBaseline: tierSyncBaseline.value,
      remark: tierRemark.value.trim() || undefined,
    });
    applyQuotaUpdateToRow(tierTarget.value.id, updated);
    noticeMessage.value = `已将 ${tierTarget.value.nickname} 调整为「${updated.quotaTierLabel}」`;
    tierTarget.value = null;
  } catch (err) {
    errorMessage.value = describeError(err, '调整配额等级失败');
  } finally {
    tierSaving.value = false;
  }
}

function openGrantEditor(u: UserSummary): void {
  tierTarget.value = null;
  ledgerTarget.value = null;
  grantTarget.value = u;
  grantAmount.value = '5000000';
  grantRemark.value = '';
  errorMessage.value = null;
  noticeMessage.value = null;
}

async function handleSaveGrant(): Promise<void> {
  if (!grantTarget.value || grantSaving.value) return;
  const parsed = Math.round(Number(grantAmount.value));
  if (!Number.isFinite(parsed) || parsed === 0) {
    errorMessage.value = '请输入非零整数额（正数赠送，负数扣减）';
    return;
  }
  grantSaving.value = true;
  errorMessage.value = null;
  noticeMessage.value = null;
  try {
    const updated = await quotaApi.grantUserQuota({
      userId: grantTarget.value.id,
      amount: parsed,
      remark: grantRemark.value.trim() || undefined,
    });
    applyQuotaUpdateToRow(grantTarget.value.id, updated);
    const sign = parsed > 0 ? `+${formatCompactTokens(parsed)}` : `-${formatCompactTokens(Math.abs(parsed))}`;
    noticeMessage.value = `已为 ${grantTarget.value.nickname} 调整配额 ${sign}`;
    grantTarget.value = null;
  } catch (err) {
    errorMessage.value = describeError(err, '调整配额失败');
  } finally {
    grantSaving.value = false;
  }
}

async function openLedgerDrawer(u: UserSummary, targetPage = 1): Promise<void> {
  tierTarget.value = null;
  grantTarget.value = null;
  ledgerTarget.value = u;
  ledgerLoading.value = true;
  errorMessage.value = null;
  try {
    const res = await quotaApi.fetchUserQuotaLedger(u.id, targetPage, 15);
    ledgerItems.value = res.items ?? [];
    ledgerTotal.value = res.total ?? 0;
    ledgerPage.value = res.page ?? targetPage;
  } catch (err) {
    errorMessage.value = describeError(err, '加载用户配额流水失败');
  } finally {
    ledgerLoading.value = false;
  }
}

async function handleToggleUserStatus(u: UserSummary): Promise<void> {
  if (statusUpdatingId.value !== null) return;
  statusUpdatingId.value = u.id;
  errorMessage.value = null;
  noticeMessage.value = null;
  const nextStatus: 0 | 1 = u.status === 1 ? 0 : 1;
  try {
    const updated = await userApi.updateUserStatus(u.id, nextStatus);
    const idx = users.value.findIndex((item) => item.id === u.id);
    if (idx >= 0) users.value[idx] = updated;
    noticeMessage.value = nextStatus === 1 ? `已启用账号：${u.nickname}` : `已禁用账号：${u.nickname}`;
  } catch (err) {
    errorMessage.value = describeError(err, '更新账号状态失败');
  } finally {
    statusUpdatingId.value = null;
  }
}

function applyQuotaUpdateToRow(
  userId: number,
  q: {
    quotaTier: number;
    quotaTierLabel: string;
    unlimited: boolean;
    totalAmount: number;
    frozenAmount: number;
    usedAmount: number;
    availableAmount: number;
  },
): void {
  const row = users.value.find((u) => u.id === userId);
  if (!row) return;
  row.quotaTier = q.quotaTier;
  row.quotaTierLabel = q.quotaTierLabel;
  row.unlimited = q.unlimited;
  row.totalAmount = q.totalAmount;
  row.frozenAmount = q.frozenAmount;
  row.usedAmount = q.usedAmount;
  row.availableAmount = q.availableAmount;
}

function tierBadgeClass(tier: number): string {
  if (tier === 0) return 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300';
  if (tier === 2) return 'bg-amber-500/15 text-amber-700 dark:text-amber-300';
  return 'bg-sky-500/12 text-sky-700 dark:text-sky-300';
}

function formatActionLabel(action: string): string {
  switch (action) {
    case 'GRANT':
      return '发放';
    case 'FREEZE':
      return '预冻结';
    case 'SETTLE':
      return '结算';
    case 'RELEASE':
      return '释放';
    case 'ADJUST':
      return '调整';
    default:
      return action;
  }
}

function formatDateTime(iso?: string | null): string {
  if (!iso) return '—';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '—';
  return d.toLocaleString('zh-CN', { hour12: false });
}
</script>

<template>
  <div data-testid="user-management-panel" class="wa-tabular-nums space-y-4">
    <!-- Filter Bar -->
    <div class="flex flex-wrap items-center gap-2">
      <div class="relative min-w-[180px] flex-1">
        <Search class="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 opacity-50" aria-hidden="true" />
        <input
          v-model="keyword"
          data-testid="user-mgmt-search-input"
          type="search"
          placeholder="搜索昵称 / 邮箱 / 用户 ID…"
          class="min-h-8.5 w-full rounded-xl border py-1.5 pr-3 pl-8 text-xs outline-none focus:border-[#0D6E76] wa-surface"
          style="border-color: var(--wa-border); color: var(--wa-text-primary)"
          @keyup.enter="handleSearch"
        />
      </div>

      <select
        v-model="tierFilter"
        aria-label="按配额等级筛选"
        class="min-h-8.5 rounded-xl border px-2.5 py-1.5 text-xs outline-none wa-surface"
        style="border-color: var(--wa-border); color: var(--wa-text-primary)"
        @change="handleSearch"
      >
        <option value="all">全部等级</option>
        <option value="0">0 级 · 无限额度</option>
        <option value="1">1 级 · 普通用户</option>
        <option value="2">2 级 · 高级会员</option>
      </select>

      <select
        v-model="statusFilter"
        aria-label="按账号状态筛选"
        class="min-h-8.5 rounded-xl border px-2.5 py-1.5 text-xs outline-none wa-surface"
        style="border-color: var(--wa-border); color: var(--wa-text-primary)"
        @change="handleSearch"
      >
        <option value="all">全部状态</option>
        <option value="1">正常</option>
        <option value="0">已禁用</option>
      </select>

      <button
        type="button"
        data-testid="user-mgmt-search-btn"
        class="inline-flex min-h-8.5 items-center gap-1 rounded-xl px-3 py-1.5 text-xs font-medium"
        style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
        @click="handleSearch"
      >
        查询
      </button>

      <button
        type="button"
        aria-label="刷新用户列表"
        :disabled="loading"
        class="inline-flex h-8.5 w-8.5 items-center justify-center rounded-xl border wa-surface"
        style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
        @click="loadUsers(page)"
      >
        <RefreshCw class="h-3.5 w-3.5" :class="loading ? 'animate-spin' : ''" aria-hidden="true" />
      </button>
    </div>

    <!-- Feedback -->
    <div
      v-if="errorMessage"
      role="alert"
      class="flex items-center gap-2 rounded-xl border border-red-500/30 bg-red-500/10 px-3 py-2 text-xs text-red-600 dark:text-red-300"
    >
      <AlertCircle class="h-4 w-4 shrink-0" aria-hidden="true" />
      <span>{{ errorMessage }}</span>
    </div>

    <div
      v-if="noticeMessage"
      role="status"
      class="flex items-center gap-2 rounded-xl bg-emerald-500/10 px-3 py-2 text-xs"
      style="color: var(--wa-emerald-text)"
    >
      <CheckCircle2 class="h-4 w-4 shrink-0" aria-hidden="true" />
      <span>{{ noticeMessage }}</span>
    </div>

    <!-- Inline Tier Adjust Card -->
    <div
      v-if="tierTarget"
      data-testid="user-tier-editor"
      class="space-y-3 rounded-2xl border p-4 wa-subtle"
      style="border-color: var(--wa-border)"
    >
      <div class="flex items-center justify-between">
        <span class="text-xs font-semibold" style="color: var(--wa-text-primary)">
          调整配额等级 · {{ tierTarget.nickname }} (#{{ tierTarget.id }})
        </span>
        <button type="button" class="p-1" style="color: var(--wa-text-muted)" @click="tierTarget = null">
          <X class="h-3.5 w-3.5" aria-hidden="true" />
        </button>
      </div>
      <div class="flex flex-wrap items-center gap-3">
        <select
          v-model.number="tierSelection"
          class="min-h-8.5 rounded-xl border px-3 py-1.5 text-xs wa-surface"
          style="border-color: var(--wa-border); color: var(--wa-text-primary)"
        >
          <option :value="0">0 级 · 无限额度（免冻结免扣减）</option>
          <option :value="1">1 级 · 普通用户（默认 5M）</option>
          <option :value="2">2 级 · 高级会员（默认 50M）</option>
        </select>
        <label class="inline-flex cursor-pointer items-center gap-1.5 text-xs" style="color: var(--wa-text-secondary)">
          <input v-model="tierSyncBaseline" type="checkbox" class="accent-[#0D6E76]" />
          <span>升级自动补齐新等级基线（降级绝不倒扣）</span>
        </label>
      </div>
      <div class="flex items-center gap-2">
        <input
          v-model="tierRemark"
          type="text"
          placeholder="备注（可选）"
          class="min-h-8.5 flex-1 rounded-xl border px-3 py-1.5 text-xs outline-none wa-surface"
          style="border-color: var(--wa-border); color: var(--wa-text-primary)"
        />
        <button
          type="button"
          data-testid="user-tier-save-btn"
          :disabled="tierSaving"
          class="inline-flex min-h-8.5 items-center gap-1.5 rounded-xl px-3.5 py-1.5 text-xs font-semibold disabled:opacity-50"
          style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
          @click="handleSaveTier"
        >
          <Loader2 v-if="tierSaving" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
          <span>确认调级</span>
        </button>
      </div>
    </div>

    <!-- Inline Grant / Adjust Quota Card -->
    <div
      v-if="grantTarget"
      data-testid="user-grant-editor"
      class="space-y-3 rounded-2xl border p-4 wa-subtle"
      style="border-color: var(--wa-border)"
    >
      <div class="flex items-center justify-between">
        <span class="text-xs font-semibold" style="color: var(--wa-text-primary)">
          增减配额 · {{ grantTarget.nickname }} (#{{ grantTarget.id }})
        </span>
        <button type="button" class="p-1" style="color: var(--wa-text-muted)" @click="grantTarget = null">
          <X class="h-3.5 w-3.5" aria-hidden="true" />
        </button>
      </div>
      <div class="flex flex-wrap items-center gap-1.5">
        <button
          v-for="preset in GRANT_PRESETS"
          :key="preset.label"
          type="button"
          class="rounded-full border px-2.5 py-0.5 text-[11px] font-medium transition hover:opacity-85 wa-surface"
          style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
          @click="grantAmount = String(preset.value)"
        >
          {{ preset.label }}
        </button>
      </div>
      <div class="flex flex-wrap items-center gap-2">
        <input
          v-model="grantAmount"
          type="number"
          placeholder="正数赠送 / 负数扣减"
          class="min-h-8.5 w-44 rounded-xl border px-3 py-1.5 font-mono text-xs outline-none wa-surface"
          style="border-color: var(--wa-border); color: var(--wa-text-primary)"
        />
        <input
          v-model="grantRemark"
          type="text"
          placeholder="备注（如：活动赠送 / 手动冲正）"
          class="min-h-8.5 min-w-[160px] flex-1 rounded-xl border px-3 py-1.5 text-xs outline-none wa-surface"
          style="border-color: var(--wa-border); color: var(--wa-text-primary)"
        />
        <button
          type="button"
          data-testid="user-grant-save-btn"
          :disabled="grantSaving"
          class="inline-flex min-h-8.5 items-center gap-1.5 rounded-xl px-3.5 py-1.5 text-xs font-semibold disabled:opacity-50"
          style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
          @click="handleSaveGrant"
        >
          <Loader2 v-if="grantSaving" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
          <span>确认调整</span>
        </button>
      </div>
    </div>

    <!-- Inline Ledger Panel -->
    <div
      v-if="ledgerTarget"
      data-testid="user-ledger-viewer"
      class="space-y-2.5 rounded-2xl border p-4 wa-subtle"
      style="border-color: var(--wa-border)"
    >
      <div class="flex items-center justify-between">
        <span class="text-xs font-semibold" style="color: var(--wa-text-primary)">
          配额流水 · {{ ledgerTarget.nickname }} (#{{ ledgerTarget.id }}) · 共 {{ ledgerTotal }} 条
        </span>
        <button type="button" class="p-1" style="color: var(--wa-text-muted)" @click="ledgerTarget = null">
          <X class="h-3.5 w-3.5" aria-hidden="true" />
        </button>
      </div>
      <div v-if="ledgerLoading" class="flex items-center gap-2 py-4 text-xs" style="color: var(--wa-text-muted)">
        <Loader2 class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
        <span>加载流水中…</span>
      </div>
      <div v-else-if="ledgerItems.length === 0" class="py-4 text-center text-xs" style="color: var(--wa-text-muted)">
        暂无流水记录
      </div>
      <div v-else class="max-h-52 overflow-y-auto rounded-xl border wa-surface" style="border-color: var(--wa-border)">
        <table class="w-full border-collapse text-left text-[11px]">
          <thead>
            <tr class="border-b" style="border-color: var(--wa-border); color: var(--wa-text-muted)">
              <th class="px-2.5 py-1.5 font-medium">类型</th>
              <th class="px-2 py-1.5 text-right font-medium">变动额</th>
              <th class="px-2 py-1.5 text-right font-medium">变动后可用</th>
              <th class="px-2 py-1.5 font-medium">备注</th>
              <th class="px-2.5 py-1.5 text-right font-medium">时间</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in ledgerItems" :key="item.id" class="border-b last:border-b-0" style="border-color: var(--wa-border)">
              <td class="px-2.5 py-1.5 font-medium" style="color: var(--wa-text-primary)">
                {{ formatActionLabel(item.actionType) }}
              </td>
              <td class="px-2 py-1.5 text-right font-mono" style="color: var(--wa-text-primary)">
                {{ formatExactTokens(item.amount) }}
              </td>
              <td class="px-2 py-1.5 text-right font-mono" style="color: var(--wa-text-secondary)">
                {{ formatCompactTokens(item.availableAfter) }}
              </td>
              <td class="max-w-[160px] truncate px-2 py-1.5" style="color: var(--wa-text-muted)">
                {{ item.remark || item.bizNo }}
              </td>
              <td class="px-2.5 py-1.5 text-right whitespace-nowrap" style="color: var(--wa-text-muted)">
                {{ formatDateTime(item.createdAt) }}
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-if="ledgerTotalPages > 1" class="flex items-center justify-end gap-2 text-[11px]">
        <button
          type="button"
          :disabled="ledgerPage <= 1 || ledgerLoading"
          class="rounded-lg border px-2 py-0.5 disabled:opacity-40 wa-surface"
          style="border-color: var(--wa-border)"
          @click="openLedgerDrawer(ledgerTarget, ledgerPage - 1)"
        >
          上一页
        </button>
        <span style="color: var(--wa-text-muted)">{{ ledgerPage }} / {{ ledgerTotalPages }}</span>
        <button
          type="button"
          :disabled="ledgerPage >= ledgerTotalPages || ledgerLoading"
          class="rounded-lg border px-2 py-0.5 disabled:opacity-40 wa-surface"
          style="border-color: var(--wa-border)"
          @click="openLedgerDrawer(ledgerTarget, ledgerPage + 1)"
        >
          下一页
        </button>
      </div>
    </div>

    <!-- Users List -->
    <div v-if="loading && !loadedOnce" class="flex items-center justify-center gap-2 py-8 text-xs" style="color: var(--wa-text-muted)">
      <Loader2 class="h-4 w-4 animate-spin" aria-hidden="true" />
      <span>正在加载用户列表…</span>
    </div>

    <div
      v-else-if="users.length === 0"
      class="rounded-2xl border border-dashed py-10 text-center text-xs"
      style="border-color: var(--wa-border); color: var(--wa-text-muted)"
    >
      未查询到匹配的用户
    </div>

    <div v-else class="space-y-2">
      <div
        v-for="u in users"
        :key="u.id"
        :data-testid="`user-mgmt-row-${u.id}`"
        class="rounded-2xl border p-3.5 wa-surface"
        style="border-color: var(--wa-border)"
      >
        <div class="flex flex-wrap items-start justify-between gap-2.5">
          <div class="min-w-0 flex-1 space-y-1">
            <div class="flex flex-wrap items-center gap-1.5">
              <span class="text-sm font-semibold" style="color: var(--wa-text-primary)">
                {{ u.nickname }}
              </span>
              <span class="font-mono text-[11px]" style="color: var(--wa-text-muted)">#{{ u.id }}</span>
              <span
                v-if="u.roles.includes('ADMIN')"
                class="inline-flex items-center gap-0.5 rounded-full bg-purple-500/15 px-1.5 py-0.5 text-[10px] font-semibold text-purple-700 dark:text-purple-300"
              >
                <Shield class="h-2.5 w-2.5" aria-hidden="true" />
                管理员
              </span>
              <span
                class="rounded-full px-2 py-0.5 text-[10.5px] font-medium"
                :class="tierBadgeClass(u.quotaTier)"
              >
                {{ u.quotaTierLabel }}
              </span>
              <span
                class="rounded-full px-1.5 py-0.5 text-[10px] font-medium"
                :class="
                  u.status === 1
                    ? 'bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
                    : 'bg-red-500/12 text-red-600 dark:text-red-300'
                "
              >
                {{ u.status === 1 ? '正常' : '已禁用' }}
              </span>
            </div>

            <p class="truncate text-xs" style="color: var(--wa-text-secondary)">
              {{ u.email || '未绑定邮箱' }} · 最近登录：{{ formatDateTime(u.lastLoginAt) }}
            </p>

            <p class="text-[11px]" style="color: var(--wa-text-muted)">
              <template v-if="u.unlimited">
                配额：无限额度（免冻结免扣减）
              </template>
              <template v-else>
                可用 <strong style="color: var(--wa-text-primary)">{{ formatCompactTokens(u.availableAmount) }}</strong>
                / 总额 {{ formatCompactTokens(u.totalAmount) }}
                · 已扣 {{ formatCompactTokens(u.usedAmount) }}
                <template v-if="u.frozenAmount > 0">· 冻结 {{ formatCompactTokens(u.frozenAmount) }}</template>
              </template>
            </p>
          </div>

          <div class="flex shrink-0 flex-wrap items-center gap-1.5">
            <button
              type="button"
              :data-testid="`user-tier-btn-${u.id}`"
              class="inline-flex min-h-7.5 items-center gap-1 rounded-lg border px-2 py-1 text-[11.5px] font-medium transition hover:opacity-85 wa-surface"
              style="border-color: var(--wa-border); color: var(--wa-text-primary)"
              @click="openTierEditor(u)"
            >
              <SlidersHorizontal class="h-3 w-3" aria-hidden="true" />
              <span>调级</span>
            </button>

            <button
              type="button"
              :data-testid="`user-grant-btn-${u.id}`"
              class="inline-flex min-h-7.5 items-center gap-1 rounded-lg border px-2 py-1 text-[11.5px] font-medium transition hover:opacity-85 wa-surface"
              style="border-color: var(--wa-border); color: var(--wa-text-primary)"
              @click="openGrantEditor(u)"
            >
              <Coins class="h-3 w-3" aria-hidden="true" />
              <span>调额</span>
            </button>

            <button
              type="button"
              :data-testid="`user-ledger-btn-${u.id}`"
              class="inline-flex min-h-7.5 items-center gap-1 rounded-lg border px-2 py-1 text-[11.5px] font-medium transition hover:opacity-85 wa-surface"
              style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
              @click="openLedgerDrawer(u, 1)"
            >
              <ReceiptText class="h-3 w-3" aria-hidden="true" />
              <span>流水</span>
            </button>

            <button
              type="button"
              :data-testid="`user-status-btn-${u.id}`"
              :disabled="statusUpdatingId === u.id || u.id === authStore.user?.id"
              :title="u.id === authStore.user?.id ? '不可禁用当前登录账号' : (u.status === 1 ? '禁用该账号' : '启用该账号')"
              class="inline-flex min-h-7.5 items-center gap-1 rounded-lg border px-2 py-1 text-[11.5px] font-medium transition disabled:cursor-not-allowed disabled:opacity-40"
              :class="
                u.status === 1
                  ? 'border-red-500/30 text-red-500 hover:bg-red-500/10'
                  : 'border-emerald-500/30 text-emerald-600 hover:bg-emerald-500/10 dark:text-emerald-400'
              "
              @click="handleToggleUserStatus(u)"
            >
              <Loader2 v-if="statusUpdatingId === u.id" class="h-3 w-3 animate-spin" aria-hidden="true" />
              <Ban v-else-if="u.status === 1" class="h-3 w-3" aria-hidden="true" />
              <UserCheck v-else class="h-3 w-3" aria-hidden="true" />
              <span>{{ u.status === 1 ? '禁用' : '启用' }}</span>
            </button>
          </div>
        </div>
      </div>
    </div>

    <!-- Pagination -->
    <div v-if="totalPages > 1" class="flex items-center justify-between pt-1 text-xs" style="color: var(--wa-text-muted)">
      <span>共 {{ total }} 位用户</span>
      <div class="flex items-center gap-2">
        <button
          type="button"
          :disabled="page <= 1 || loading"
          class="rounded-lg border px-2.5 py-1 disabled:opacity-40 wa-surface"
          style="border-color: var(--wa-border)"
          @click="loadUsers(page - 1)"
        >
          上一页
        </button>
        <span>{{ page }} / {{ totalPages }}</span>
        <button
          type="button"
          :disabled="page >= totalPages || loading"
          class="rounded-lg border px-2.5 py-1 disabled:opacity-40 wa-surface"
          style="border-color: var(--wa-border)"
          @click="loadUsers(page + 1)"
        >
          下一页
        </button>
      </div>
    </div>
  </div>
</template>
