<script setup lang="ts">
import { computed } from 'vue';
import { Coins, KeyRound, Loader2, ReceiptText, RefreshCw } from 'lucide-vue-next';
import type { UserQuota } from '@/types/quota';
import { formatCompactTokens, formatExactTokens } from '@/utils/telemetry';

const props = defineProps<{
  quota: UserQuota | null;
  loading?: boolean;
}>();

const emit = defineEmits<{
  (e: 'refresh'): void;
  (e: 'open-ledger'): void;
  (e: 'open-models'): void;
}>();

const usedPercent = computed(() => {
  const q = props.quota;
  if (!q || q.unlimited || q.totalAmount <= 0) return 0;
  return Math.min(100, Math.max(0, (q.usedAmount / q.totalAmount) * 100));
});

const frozenPercent = computed(() => {
  const q = props.quota;
  if (!q || q.unlimited || q.totalAmount <= 0) return 0;
  return Math.min(100 - usedPercent.value, Math.max(0, (q.frozenAmount / q.totalAmount) * 100));
});

const tierBadgeClass = computed(() => {
  const tier = props.quota?.quotaTier ?? 1;
  if (tier === 0) return 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300';
  if (tier === 2) return 'bg-amber-500/15 text-amber-700 dark:text-amber-300';
  return 'bg-sky-500/12 text-sky-700 dark:text-sky-300';
});

const discountLabel = computed(() => {
  const d = props.quota?.cacheReadDiscount ?? 0.2;
  return `${d}x`;
});
</script>

<template>
  <section
    data-testid="account-quota-card"
    class="wa-tabular-nums rounded-2xl border p-4 wa-surface"
    style="border-color: var(--wa-border)"
  >
    <div class="flex items-start justify-between gap-3">
      <div class="space-y-1">
        <div class="flex items-center gap-2">
          <Coins class="h-4 w-4" style="color: var(--wa-brand)" aria-hidden="true" />
          <span class="text-xs font-medium" style="color: var(--wa-text-secondary)">
            平台 Token 配额
          </span>
          <span
            v-if="quota"
            data-testid="quota-tier-badge"
            class="rounded-full px-2 py-0.5 text-[10.5px] font-semibold"
            :class="tierBadgeClass"
          >
            {{ quota.quotaTierLabel || (quota.unlimited ? '无限额度' : '普通用户') }}
          </span>
        </div>

        <div v-if="loading && !quota" class="flex items-center gap-2 py-2 text-xs" style="color: var(--wa-text-muted)">
          <Loader2 class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
          <span>正在加载配额账户…</span>
        </div>

        <template v-else-if="quota">
          <div class="flex items-baseline gap-2 pt-0.5">
            <span
              data-testid="quota-available-amount"
              class="text-2xl font-bold tracking-tight"
              style="color: var(--wa-text-primary)"
            >
              {{ quota.unlimited ? '无限额度' : formatCompactTokens(quota.availableAmount) }}
            </span>
            <span v-if="!quota.unlimited" class="text-xs" style="color: var(--wa-text-muted)">
              可用 / 总计 {{ formatCompactTokens(quota.totalAmount) }}
            </span>
          </div>
          <p v-if="!quota.unlimited" class="text-[11px]" style="color: var(--wa-text-muted)">
            已扣减 {{ formatExactTokens(quota.usedAmount) }}
            <template v-if="quota.frozenAmount > 0">
              · 运行中冻结 {{ formatCompactTokens(quota.frozenAmount) }}
            </template>
            · 缓存读取享 {{ discountLabel }} 折算
          </p>
          <p v-else class="text-[11px]" style="color: var(--wa-text-muted)">
            当前账号享有平台免限额权限，不扣除免费 Token 配额
          </p>
        </template>
      </div>

      <button
        type="button"
        aria-label="刷新配额余额"
        title="刷新配额余额"
        :disabled="loading"
        class="inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border transition hover:opacity-80 disabled:opacity-50 wa-subtle"
        style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
        @click="emit('refresh')"
      >
        <RefreshCw class="h-3.5 w-3.5" :class="loading ? 'animate-spin' : ''" aria-hidden="true" />
      </button>
    </div>

    <!-- Three-Segment Progress Bar -->
    <div
      v-if="quota && !quota.unlimited"
      class="mt-3.5 space-y-1.5"
    >
      <div
        class="flex h-2 w-full overflow-hidden rounded-full wa-subtle"
        role="progressbar"
        :aria-valuenow="Math.round(usedPercent)"
        aria-valuemin="0"
        aria-valuemax="100"
        aria-label="平台配额使用进度"
      >
        <div
          class="h-full transition-[width] duration-200"
          style="background-color: var(--wa-brand)"
          :style="{ width: `${usedPercent.toFixed(2)}%` }"
        />
        <div
          v-if="frozenPercent > 0"
          class="h-full bg-amber-400/80 transition-[width] duration-200"
          :style="{ width: `${frozenPercent.toFixed(2)}%` }"
        />
      </div>
      <div class="flex items-center justify-between text-[10.5px]" style="color: var(--wa-text-muted)">
        <div class="flex items-center gap-3">
          <span class="inline-flex items-center gap-1">
            <span class="h-2 w-2 rounded-full" style="background-color: var(--wa-brand)" />
            已扣减
          </span>
          <span v-if="quota.frozenAmount > 0" class="inline-flex items-center gap-1">
            <span class="h-2 w-2 rounded-full bg-amber-400" />
            运行冻结
          </span>
          <span class="inline-flex items-center gap-1">
            <span class="h-2 w-2 rounded-full border" style="border-color: var(--wa-border-strong)" />
            剩余可用
          </span>
        </div>
        <span>使用自有 API Key 免扣配额</span>
      </div>
    </div>

    <!-- Bottom Quick Action Row (DeepSeek Harness style) -->
    <div
      class="mt-4 flex flex-wrap items-center justify-between gap-2 border-t pt-3"
      style="border-color: var(--wa-border)"
    >
      <span class="text-[11.5px]" style="color: var(--wa-text-muted)">
        配额不足时可随时接入自有 OpenAI / Anthropic 兼容接口
      </span>
      <div class="flex items-center gap-2">
        <button
          type="button"
          data-testid="quota-open-ledger-btn"
          class="inline-flex min-h-8 items-center gap-1.5 rounded-lg border px-3 py-1 text-xs font-medium transition hover:opacity-85 wa-surface"
          style="border-color: var(--wa-border); color: var(--wa-text-primary)"
          @click="emit('open-ledger')"
        >
          <ReceiptText class="h-3.5 w-3.5" aria-hidden="true" />
          <span>查询流水</span>
        </button>
        <button
          type="button"
          data-testid="quota-open-models-btn"
          class="inline-flex min-h-8 items-center gap-1.5 rounded-lg px-3 py-1 text-xs font-semibold transition hover:opacity-90"
          style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
          @click="emit('open-models')"
        >
          <KeyRound class="h-3.5 w-3.5" aria-hidden="true" />
          <span>配置自有 API</span>
        </button>
      </div>
    </div>
  </section>
</template>
