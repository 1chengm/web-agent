<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { AlertCircle, BarChart3, Loader2, ReceiptText, RefreshCw } from 'lucide-vue-next';
import { ApiError } from '@/api/client';
import * as quotaApi from '@/api/quota';
import * as userApi from '@/api/user';
import type { DailyUsagePoint, UserDailyUsage } from '@/types/conversation';
import type { QuotaLedgerItem } from '@/types/quota';
import {
  computeCacheHitPercent,
  formatCompactTokens,
  formatExactTokens,
} from '@/utils/telemetry';

const props = withDefaults(
  defineProps<{
    active: boolean;
    initialView?: 'daily' | 'ledger';
  }>(),
  {
    initialView: 'daily',
  },
);

const viewMode = ref<'daily' | 'ledger'>(props.initialView);

const DAY_OPTIONS = [7, 14, 30] as const;
type DayOption = (typeof DAY_OPTIONS)[number];

const selectedDays = ref<DayOption>(14);
const loading = ref(false);
const loadedOnce = ref(false);
const errorMessage = ref<string | null>(null);
const usageData = ref<UserDailyUsage | null>(null);

// Quota ledger state
const ledgerItems = ref<QuotaLedgerItem[]>([]);
const ledgerTotal = ref(0);
const ledgerPage = ref(1);
const ledgerLoading = ref(false);
const ledgerLoadedOnce = ref(false);
const ledgerError = ref<string | null>(null);
const ledgerTotalPages = computed(() => Math.max(1, Math.ceil(ledgerTotal.value / 20)));

async function loadLedger(targetPage = ledgerPage.value): Promise<void> {
  ledgerLoading.value = true;
  ledgerError.value = null;
  try {
    const res = await quotaApi.fetchMyQuotaLedger(targetPage, 20);
    ledgerItems.value = res.items ?? [];
    ledgerTotal.value = res.total ?? 0;
    ledgerPage.value = res.page ?? targetPage;
    ledgerLoadedOnce.value = true;
  } catch (err) {
    ledgerError.value =
      err instanceof ApiError || err instanceof Error ? err.message : '加载配额变动流水失败';
  } finally {
    ledgerLoading.value = false;
  }
}

function formatActionLabel(action: string): string {
  switch (action) {
    case 'GRANT':
      return '发放';
    case 'FREEZE':
      return '预冻结';
    case 'SETTLE':
      return '结算扣减';
    case 'RELEASE':
      return '释放解冻';
    case 'ADJUST':
      return '手动调整';
    default:
      return action;
  }
}

function formatLedgerTime(iso?: string | null): string {
  if (!iso) return '—';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '—';
  return d.toLocaleString('zh-CN', { hour12: false });
}

watch(
  () => props.initialView,
  (nextView) => {
    if (nextView) {
      viewMode.value = nextView;
    }
  },
);

async function loadDailyUsage(days: DayOption = selectedDays.value): Promise<void> {
  loading.value = true;
  errorMessage.value = null;
  try {
    const res = await userApi.fetchUserDailyUsage(days);
    usageData.value = res;
    loadedOnce.value = true;
  } catch (err) {
    if (err instanceof ApiError || err instanceof Error) {
      errorMessage.value = err.message;
    } else {
      errorMessage.value = '加载每日用量统计失败';
    }
  } finally {
    loading.value = false;
  }
}

function selectRange(days: DayOption): void {
  if (selectedDays.value === days && loadedOnce.value) return;
  selectedDays.value = days;
  void loadDailyUsage(days);
}

watch(
  () => [props.active, viewMode.value] as const,
  ([isActive, mode]) => {
    if (!isActive) return;
    if (mode === 'daily' && !loadedOnce.value && !loading.value) {
      void loadDailyUsage(selectedDays.value);
    } else if (mode === 'ledger' && !ledgerLoadedOnce.value && !ledgerLoading.value) {
      void loadLedger(1);
    }
  },
  { immediate: true },
);

const summaryCacheHit = computed(() => {
  const s = usageData.value?.summary;
  if (!s) return null;
  const billed = s.uncachedInputTokens + s.cacheReadTokens + s.cacheWriteTokens;
  return computeCacheHitPercent(s.cacheReadTokens, billed);
});

const dailyList = computed<DailyUsagePoint[]>(() => usageData.value?.daily ?? []);

const maxDailyTokens = computed(() => {
  let max = 0;
  for (const item of dailyList.value) {
    if (item.totalTokens > max) max = item.totalTokens;
  }
  return max;
});

const hasAnyCacheWrite = computed(() =>
  dailyList.value.some((item) => item.cacheWriteTokens > 0),
);

const activeDailyRows = computed(() =>
  [...dailyList.value].filter((item) => item.totalTokens > 0 || item.turnCount > 0).reverse(),
);

function barHeightPercent(value: number): string {
  const max = maxDailyTokens.value;
  if (max <= 0 || value <= 0) return '0%';
  return `${Math.max(2, (value * 100) / max).toFixed(2)}%`;
}

function segmentSharePercent(part: number, total: number): string {
  if (total <= 0 || part <= 0) return '0%';
  return `${((part * 100) / total).toFixed(2)}%`;
}

function shortDateLabel(isoDate: string): string {
  return isoDate.length >= 10 ? isoDate.slice(5) : isoDate;
}

function shouldShowTickLabel(index: number, total: number): boolean {
  if (total <= 7) return true;
  if (total <= 14) return index === 0 || index === total - 1 || index % 2 === 0;
  return index === 0 || index === total - 1 || index % 5 === 0;
}

function pointCacheHit(point: DailyUsagePoint): number | null {
  const billed = point.uncachedInputTokens + point.cacheReadTokens + point.cacheWriteTokens;
  return computeCacheHitPercent(point.cacheReadTokens, billed);
}

function buildDayTooltip(point: DailyUsagePoint): string {
  const hit = pointCacheHit(point);
  const hitText = hit != null ? ` · 缓存命中 ${hit}%` : '';
  return `${point.date} · 总计 ${formatExactTokens(point.totalTokens)}${hitText} · ${point.turnCount} 轮 ${point.stepCount} 步`;
}
</script>

<template>
  <div
    data-testid="user-usage-panel"
    class="wa-tabular-nums space-y-4"
  >
    <!-- Sub-view Switcher: Daily Trend vs Quota Ledger -->
    <div class="flex flex-wrap items-center justify-between gap-2">
      <div
        role="tablist"
        aria-label="用量统计视图"
        class="inline-flex items-center gap-1 rounded-xl border p-0.5 wa-subtle"
        style="border-color: var(--wa-border)"
      >
        <button
          type="button"
          role="tab"
          data-testid="usage-view-daily"
          :aria-selected="viewMode === 'daily'"
          class="inline-flex items-center gap-1.5 rounded-lg px-2.5 py-1 text-xs font-medium transition"
          :class="viewMode === 'daily' ? 'shadow-2xs wa-surface' : 'hover:opacity-80'"
          :style="viewMode === 'daily' ? 'color: var(--wa-text-primary)' : 'color: var(--wa-text-secondary)'"
          @click="viewMode = 'daily'"
        >
          <BarChart3 class="h-3.5 w-3.5" aria-hidden="true" />
          <span>每日用量趋势</span>
        </button>
        <button
          type="button"
          role="tab"
          data-testid="usage-view-ledger"
          :aria-selected="viewMode === 'ledger'"
          class="inline-flex items-center gap-1.5 rounded-lg px-2.5 py-1 text-xs font-medium transition"
          :class="viewMode === 'ledger' ? 'shadow-2xs wa-surface' : 'hover:opacity-80'"
          :style="viewMode === 'ledger' ? 'color: var(--wa-text-primary)' : 'color: var(--wa-text-secondary)'"
          @click="viewMode = 'ledger'"
        >
          <ReceiptText class="h-3.5 w-3.5" aria-hidden="true" />
          <span>配额变动流水</span>
        </button>
      </div>

      <div v-if="viewMode === 'daily'" class="flex items-center gap-1.5">
        <div
          role="group"
          aria-label="统计周期"
          class="inline-flex items-center gap-0.5 rounded-xl p-0.5 wa-subtle"
        >
          <button
            v-for="days in DAY_OPTIONS"
            :key="days"
            type="button"
            :data-testid="`usage-range-${days}`"
            :aria-pressed="selectedDays === days"
            class="rounded-lg px-2.5 py-1 text-xs font-medium transition"
            :class="selectedDays === days ? 'shadow-2xs wa-surface' : 'hover:opacity-80'"
            :style="
              selectedDays === days
                ? 'color: var(--wa-text-primary)'
                : 'color: var(--wa-text-secondary)'
            "
            @click="selectRange(days)"
          >
            近 {{ days }} 天
          </button>
        </div>

        <button
          type="button"
          data-testid="usage-refresh-btn"
          :disabled="loading"
          aria-label="刷新用量统计"
          title="刷新用量统计"
          class="inline-flex h-7.5 w-7.5 items-center justify-center rounded-lg border transition hover:opacity-85 disabled:opacity-50 wa-surface"
          style="color: var(--wa-text-secondary)"
          @click="loadDailyUsage(selectedDays)"
        >
          <RefreshCw class="h-3.5 w-3.5" :class="loading ? 'animate-spin' : ''" aria-hidden="true" />
        </button>
      </div>

      <button
        v-else
        type="button"
        data-testid="ledger-refresh-btn"
        :disabled="ledgerLoading"
        aria-label="刷新配额流水"
        class="inline-flex h-7.5 w-7.5 items-center justify-center rounded-lg border transition hover:opacity-85 disabled:opacity-50 wa-surface"
        style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
        @click="loadLedger(ledgerPage)"
      >
        <RefreshCw class="h-3.5 w-3.5" :class="ledgerLoading ? 'animate-spin' : ''" aria-hidden="true" />
      </button>
    </div>

    <!-- Quota Ledger View -->
    <template v-if="viewMode === 'ledger'">
      <div
        v-if="ledgerError"
        role="alert"
        class="flex items-center gap-2 rounded-xl border border-red-500/30 bg-red-500/10 px-3 py-2 text-xs text-red-600 dark:text-red-300"
      >
        <AlertCircle class="h-4 w-4 shrink-0" aria-hidden="true" />
        <span>{{ ledgerError }}</span>
      </div>

      <div
        v-if="ledgerLoading && !ledgerLoadedOnce"
        class="flex items-center justify-center gap-2 py-10 text-xs"
        style="color: var(--wa-text-muted)"
      >
        <Loader2 class="h-4 w-4 animate-spin" aria-hidden="true" />
        <span>正在加载配额变动流水…</span>
      </div>

      <div
        v-else-if="ledgerItems.length === 0"
        data-testid="usage-ledger-empty"
        class="flex flex-col items-center justify-center rounded-xl border border-dashed px-4 py-10 text-center"
        style="border-color: var(--wa-border); color: var(--wa-text-muted)"
      >
        <ReceiptText class="mb-2 h-7 w-7 opacity-40" aria-hidden="true" />
        <p class="text-xs font-medium" style="color: var(--wa-text-secondary)">暂无配额变动记录</p>
      </div>

      <template v-else>
        <div
          data-testid="usage-ledger-table"
          tabindex="0"
          role="region"
          aria-label="配额变动流水表"
          class="overflow-x-auto rounded-xl border wa-surface"
          style="border-color: var(--wa-border)"
        >
          <table class="w-full border-collapse text-left text-[11.5px]">
            <thead>
              <tr class="border-b text-[11px]" style="border-color: var(--wa-border); color: var(--wa-text-muted)">
                <th class="px-3 py-2 font-medium">动作</th>
                <th class="px-2 py-2 text-right font-medium">数额</th>
                <th class="px-2 py-2 text-right font-medium">变动后可用</th>
                <th class="px-2 py-2 font-medium">备注</th>
                <th class="px-3 py-2 text-right font-medium">时间</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="item in ledgerItems"
                :key="item.id"
                class="border-b last:border-b-0"
                style="border-color: var(--wa-border)"
              >
                <td class="px-3 py-2 font-medium" style="color: var(--wa-text-primary)">
                  {{ formatActionLabel(item.actionType) }}
                </td>
                <td class="px-2 py-2 text-right font-mono" style="color: var(--wa-text-primary)">
                  {{ formatExactTokens(item.amount) }}
                </td>
                <td class="px-2 py-2 text-right font-mono" style="color: var(--wa-text-secondary)">
                  {{ formatCompactTokens(item.availableAfter) }}
                </td>
                <td class="max-w-[180px] truncate px-2 py-2" style="color: var(--wa-text-muted)">
                  {{ item.remark || item.bizNo }}
                </td>
                <td class="px-3 py-2 text-right whitespace-nowrap" style="color: var(--wa-text-muted)">
                  {{ formatLedgerTime(item.createdAt) }}
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <div v-if="ledgerTotalPages > 1" class="flex items-center justify-between text-xs" style="color: var(--wa-text-muted)">
          <span>共 {{ ledgerTotal }} 条记录</span>
          <div class="flex items-center gap-2">
            <button
              type="button"
              :disabled="ledgerPage <= 1 || ledgerLoading"
              class="rounded-lg border px-2.5 py-1 disabled:opacity-40 wa-surface"
              style="border-color: var(--wa-border)"
              @click="loadLedger(ledgerPage - 1)"
            >
              上一页
            </button>
            <span>{{ ledgerPage }} / {{ ledgerTotalPages }}</span>
            <button
              type="button"
              :disabled="ledgerPage >= ledgerTotalPages || ledgerLoading"
              class="rounded-lg border px-2.5 py-1 disabled:opacity-40 wa-surface"
              style="border-color: var(--wa-border)"
              @click="loadLedger(ledgerPage + 1)"
            >
              下一页
            </button>
          </div>
        </div>
      </template>
    </template>

    <!-- Daily Trend View -->
    <template v-else>

    <!-- Error Banner -->
    <div
      v-if="errorMessage"
      role="alert"
      data-testid="usage-error-alert"
      class="flex items-center gap-2 rounded-xl border border-red-500/30 bg-red-500/10 px-3 py-2 text-xs text-red-600 dark:text-red-300"
    >
      <AlertCircle class="h-4 w-4 shrink-0" aria-hidden="true" />
      <span>{{ errorMessage }}</span>
    </div>

    <!-- Loading Skeleton -->
    <div
      v-if="loading && !usageData"
      data-testid="usage-loading"
      class="flex items-center justify-center gap-2 py-10 text-xs"
      style="color: var(--wa-text-muted)"
    >
      <Loader2 class="h-4 w-4 animate-spin" aria-hidden="true" />
      <span>正在加载每日用量统计…</span>
    </div>

    <template v-else-if="usageData">
      <!-- 4 Pure-Token Summary Cards -->
      <div class="grid grid-cols-2 gap-2.5 sm:grid-cols-4">
        <div
          data-testid="usage-card-today"
          class="rounded-xl border p-3 wa-subtle"
          style="border-color: var(--wa-border)"
        >
          <p class="text-[11px]" style="color: var(--wa-text-muted)">今日用量</p>
          <p class="mt-1 text-base font-semibold" style="color: var(--wa-text-primary)">
            {{ formatCompactTokens(usageData.today.totalTokens) }} tok
          </p>
          <p class="mt-0.5 text-[10.5px]" style="color: var(--wa-text-secondary)">
            {{ usageData.today.turnCount }} 轮 · {{ usageData.today.stepCount }} 步
          </p>
        </div>

        <div
          data-testid="usage-card-total"
          class="rounded-xl border p-3 wa-subtle"
          style="border-color: var(--wa-border)"
        >
          <p class="text-[11px]" style="color: var(--wa-text-muted)">
            近 {{ usageData.days }} 天总量
          </p>
          <p class="mt-1 text-base font-semibold" style="color: var(--wa-text-primary)">
            {{ formatCompactTokens(usageData.summary.totalTokens) }} tok
          </p>
          <p class="mt-0.5 truncate text-[10.5px]" style="color: var(--wa-text-secondary)">
            {{ formatExactTokens(usageData.summary.totalTokens) }}
          </p>
        </div>

        <div
          data-testid="usage-card-cache"
          class="rounded-xl border p-3 wa-subtle"
          style="border-color: var(--wa-border)"
        >
          <p class="text-[11px]" style="color: var(--wa-text-muted)">平均缓存命中</p>
          <p class="mt-1 text-base font-semibold" style="color: var(--wa-text-primary)">
            {{ summaryCacheHit !== null ? `${summaryCacheHit}%` : '—' }}
          </p>
          <p class="mt-0.5 truncate text-[10.5px]" style="color: var(--wa-text-secondary)">
            缓存读 {{ formatCompactTokens(usageData.summary.cacheReadTokens) }}
          </p>
        </div>

        <div
          data-testid="usage-card-activity"
          class="rounded-xl border p-3 wa-subtle"
          style="border-color: var(--wa-border)"
        >
          <p class="text-[11px]" style="color: var(--wa-text-muted)">轮次 / 步数</p>
          <p class="mt-1 text-base font-semibold" style="color: var(--wa-text-primary)">
            {{ usageData.summary.turnCount }} 轮
          </p>
          <p class="mt-0.5 text-[10.5px]" style="color: var(--wa-text-secondary)">
            共 {{ usageData.summary.stepCount }} 步推理
          </p>
        </div>
      </div>

      <!-- Empty State -->
      <div
        v-if="usageData.summary.totalTokens === 0 && usageData.summary.turnCount === 0"
        data-testid="usage-empty-state"
        class="flex flex-col items-center justify-center rounded-xl border border-dashed px-4 py-10 text-center"
        style="border-color: var(--wa-border); color: var(--wa-text-muted)"
      >
        <BarChart3 class="mb-2 h-7 w-7 opacity-40" aria-hidden="true" />
        <p class="text-xs font-medium" style="color: var(--wa-text-secondary)">
          近 {{ usageData.days }} 天暂无用量记录
        </p>
        <p class="mt-1 text-[11px]">发起对话或任务后，系统将自动按日汇总 Token 与缓存命中趋势</p>
      </div>

      <template v-else>
        <!-- Pure CSS Stacked Daily Bar Chart -->
        <div
          class="rounded-xl border p-3.5 wa-surface"
          style="border-color: var(--wa-border)"
        >
          <div class="mb-3 flex flex-wrap items-center justify-between gap-2 text-[11px]">
            <span class="font-medium" style="color: var(--wa-text-primary)">每日趋势</span>
            <div class="flex flex-wrap items-center gap-3" style="color: var(--wa-text-secondary)">
              <span class="inline-flex items-center gap-1">
                <span class="h-2 w-2 rounded-xs" style="background-color: #60a5fa" aria-hidden="true" />
                未缓存输入
              </span>
              <span class="inline-flex items-center gap-1">
                <span class="h-2 w-2 rounded-xs" style="background-color: #10b981" aria-hidden="true" />
                缓存读取
              </span>
              <span v-if="hasAnyCacheWrite" class="inline-flex items-center gap-1">
                <span class="h-2 w-2 rounded-xs" style="background-color: #f59e0b" aria-hidden="true" />
                缓存写入
              </span>
              <span class="inline-flex items-center gap-1">
                <span class="h-2 w-2 rounded-xs" style="background-color: #a855f7" aria-hidden="true" />
                输出
              </span>
            </div>
          </div>

          <div
            data-testid="usage-daily-chart"
            class="flex h-36 items-end gap-1 pt-2"
            role="img"
            :aria-label="`近 ${usageData.days} 天每日 Token 用量柱状图`"
          >
            <div
              v-for="(point, idx) in dailyList"
              :key="point.date"
              :title="buildDayTooltip(point)"
              class="flex h-full min-w-0 flex-1 flex-col items-center justify-end gap-1"
            >
              <div class="flex w-full flex-1 items-end justify-center">
                <div
                  v-if="point.totalTokens > 0"
                  class="flex w-full max-w-[20px] flex-col-reverse overflow-hidden rounded-t-sm transition-[height] duration-200"
                  :style="{ height: barHeightPercent(point.totalTokens) }"
                >
                  <div
                    v-if="point.uncachedInputTokens > 0"
                    style="background-color: #60a5fa"
                    :style="{ height: segmentSharePercent(point.uncachedInputTokens, point.totalTokens) }"
                  />
                  <div
                    v-if="point.cacheReadTokens > 0"
                    style="background-color: #10b981"
                    :style="{ height: segmentSharePercent(point.cacheReadTokens, point.totalTokens) }"
                  />
                  <div
                    v-if="point.cacheWriteTokens > 0"
                    style="background-color: #f59e0b"
                    :style="{ height: segmentSharePercent(point.cacheWriteTokens, point.totalTokens) }"
                  />
                  <div
                    v-if="point.outputTokens > 0"
                    style="background-color: #a855f7"
                    :style="{ height: segmentSharePercent(point.outputTokens, point.totalTokens) }"
                  />
                </div>
                <div
                  v-else
                  class="h-0.5 w-full max-w-[20px] rounded-full opacity-40"
                  style="background-color: var(--wa-border-strong)"
                />
              </div>

              <span
                class="h-3.5 text-[9.5px] leading-none"
                style="color: var(--wa-text-muted)"
              >
                {{ shouldShowTickLabel(idx, dailyList.length) ? shortDateLabel(point.date) : '' }}
              </span>
            </div>
          </div>
        </div>

        <!-- Compact Daily Breakdown Table -->
        <div
          tabindex="0"
          role="region"
          aria-label="每日用量明细表"
          class="overflow-x-auto rounded-xl border wa-surface"
          style="border-color: var(--wa-border)"
        >
          <table class="w-full border-collapse text-left text-[11.5px]">
            <thead>
              <tr
                class="border-b text-[11px]"
                style="border-color: var(--wa-border); color: var(--wa-text-muted)"
              >
                <th class="px-3 py-2 font-medium">日期</th>
                <th class="px-2 py-2 text-right font-medium">总用量</th>
                <th class="px-2 py-2 text-right font-medium">缓存命中</th>
                <th class="px-2 py-2 text-right font-medium">输出</th>
                <th class="px-3 py-2 text-right font-medium">轮 / 步</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="row in activeDailyRows"
                :key="row.date"
                :data-testid="`usage-daily-row-${row.date}`"
                class="border-b last:border-b-0"
                style="border-color: var(--wa-border)"
              >
                <td class="px-3 py-2 font-medium" style="color: var(--wa-text-primary)">
                  {{ row.date }}
                </td>
                <td class="px-2 py-2 text-right font-medium" style="color: var(--wa-text-primary)">
                  {{ formatCompactTokens(row.totalTokens) }}
                </td>
                <td class="px-2 py-2 text-right" style="color: var(--wa-text-secondary)">
                  {{ pointCacheHit(row) !== null ? `${pointCacheHit(row)}%` : '—' }}
                </td>
                <td class="px-2 py-2 text-right" style="color: var(--wa-text-secondary)">
                  {{ formatCompactTokens(row.outputTokens) }}
                </td>
                <td class="px-3 py-2 text-right" style="color: var(--wa-text-muted)">
                  {{ row.turnCount }} / {{ row.stepCount }}
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </template>
    </template>
    </template>
  </div>
</template>
