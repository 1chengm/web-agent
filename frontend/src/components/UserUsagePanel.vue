<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { AlertCircle, BarChart3, Loader2, RefreshCw } from 'lucide-vue-next';
import { ApiError } from '@/api/client';
import * as userApi from '@/api/user';
import type { DailyUsagePoint, UserDailyUsage } from '@/types/conversation';
import {
  computeCacheHitPercent,
  formatCompactTokens,
  formatExactTokens,
} from '@/utils/telemetry';

const props = defineProps<{
  active: boolean;
}>();

const DAY_OPTIONS = [7, 14, 30] as const;
type DayOption = (typeof DAY_OPTIONS)[number];

const selectedDays = ref<DayOption>(14);
const loading = ref(false);
const loadedOnce = ref(false);
const errorMessage = ref<string | null>(null);
const usageData = ref<UserDailyUsage | null>(null);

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
  () => props.active,
  (isActive) => {
    if (isActive && !loadedOnce.value && !loading.value) {
      void loadDailyUsage(selectedDays.value);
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
    class="wa-tabular-nums space-y-4 overflow-y-auto px-5 py-5"
  >
    <!-- Header Controls -->
    <div class="flex flex-wrap items-center justify-between gap-2">
      <div>
        <h3 class="text-sm font-semibold" style="color: var(--wa-text-primary)">
          每日 Token 用量统计
        </h3>
        <p class="mt-0.5 text-[11.5px]" style="color: var(--wa-text-muted)">
          基于对话账本按日聚合（Asia/Shanghai），不含费用估算
        </p>
      </div>

      <div class="flex items-center gap-1.5">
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
    </div>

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
          class="overflow-hidden rounded-xl border wa-surface"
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
  </div>
</template>
