<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { Database, Gauge } from 'lucide-vue-next';
import { useConversationStore } from '@/stores/conversation';
import { useTurnStore } from '@/stores/turn';
import {
  computeAvgTtftMs,
  computeCacheHitPercent,
  computeContextMetrics,
  computeTps,
  formatCompactTokens,
  formatDurationZh,
  formatExactTokens,
  mergeLiveTelemetry,
} from '@/utils/telemetry';

type DockPopoverKey = 'activity' | 'usage' | 'context';

const ANCHOR_NAMES: Record<DockPopoverKey, string> = {
  activity: '--stats-dock-activity',
  usage: '--stats-dock-usage',
  context: '--stats-dock-context',
};

const conversationStore = useConversationStore();
const turnStore = useTurnStore();

const dockRootRef = ref<HTMLElement | null>(null);
const openPopover = ref<DockPopoverKey | null>(null);
const fallbackStyle = ref<Record<string, string>>({});

const triggerRefs = ref<Partial<Record<DockPopoverKey, HTMLButtonElement | null>>>({});
const popoverRefs = ref<Partial<Record<DockPopoverKey, HTMLElement | null>>>({});

const supportsNativePopover =
  typeof HTMLElement !== 'undefined' &&
  typeof HTMLElement.prototype.showPopover === 'function';

function supportsAnchorPositioning(): boolean {
  return (
    typeof CSS !== 'undefined' &&
    typeof CSS.supports === 'function' &&
    CSS.supports('position-area', 'block-start')
  );
}

const telemetry = computed(() =>
  mergeLiveTelemetry(conversationStore.sessionTelemetry, turnStore.streamingUsage),
);

const tps = computed(() =>
  telemetry.value
    ? computeTps(telemetry.value.decodeTokens, telemetry.value.decodeMs)
    : null,
);

const avgTtftMs = computed(() =>
  telemetry.value
    ? computeAvgTtftMs(telemetry.value.ttftMs, telemetry.value.ttftSteps)
    : null,
);

const billedInputTokens = computed(() => {
  if (!telemetry.value) return 0;
  return (
    telemetry.value.uncachedInputTokens +
    telemetry.value.cacheReadTokens +
    telemetry.value.cacheWriteTokens
  );
});

const cacheHitPercent = computed(() =>
  telemetry.value
    ? computeCacheHitPercent(telemetry.value.cacheReadTokens, billedInputTokens.value)
    : null,
);

const contextMetrics = computed(() =>
  computeContextMetrics(telemetry.value?.context ?? null),
);

const showActivityPill = computed(() => (telemetry.value?.steps ?? 0) > 0);
const showUsagePill = computed(() => (telemetry.value?.totalTokens ?? 0) > 0);
const showContextPill = computed(() => contextMetrics.value !== null);

const hasAnyPill = computed(
  () => showActivityPill.value || showUsagePill.value || showContextPill.value,
);

const RING_RADIUS = 5.5;
const RING_CIRCUMFERENCE = 2 * Math.PI * RING_RADIUS;

const contextRingDashOffset = computed(() => {
  const pct = contextMetrics.value?.percent ?? 0;
  return RING_CIRCUMFERENCE * (1 - Math.min(100, Math.max(0, pct)) / 100);
});

const contextRingStrokeColor = computed(() => {
  const pct = contextMetrics.value?.percent ?? 0;
  if (pct >= 85) return '#ef4444';
  if (pct >= 65) return '#f59e0b';
  return 'var(--wa-text-secondary)';
});

const activityRows = computed(() => {
  const data = telemetry.value;
  if (!data) return [];
  const rows: Array<{ key: string; label: string; value: string }> = [];
  if (data.llmMs > 0) {
    rows.push({ key: 'llm', label: '模型用时', value: formatDurationZh(data.llmMs) });
  }
  if (data.toolMs > 0) {
    rows.push({ key: 'tool', label: '工具调用用时', value: formatDurationZh(data.toolMs) });
  }
  if (avgTtftMs.value !== null && avgTtftMs.value > 0) {
    rows.push({
      key: 'ttft',
      label: '首 token 平均（TTFT）',
      value: formatDurationZh(avgTtftMs.value),
    });
  }
  if (tps.value !== null && tps.value > 0) {
    rows.push({ key: 'tps', label: '输出速度（TPS）', value: `${tps.value} tok/s` });
  }
  return rows;
});

function setTriggerRef(key: DockPopoverKey, el: Element | null): void {
  triggerRefs.value[key] = el as HTMLButtonElement | null;
}

function setPopoverRef(key: DockPopoverKey, el: Element | null): void {
  popoverRefs.value[key] = el as HTMLElement | null;
}

function isCompactViewport(): boolean {
  return typeof window !== 'undefined' && window.innerWidth < 640;
}

function computeFallbackCoords(key: DockPopoverKey, widthPx: number): Record<string, string> {
  const trigger = triggerRefs.value[key];
  if (!trigger || typeof window === 'undefined') {
    return {};
  }
  const rect = trigger.getBoundingClientRect();
  const margin = 12;
  const bottom = Math.max(margin, window.innerHeight - rect.top + 8);
  if (window.innerWidth < 640) {
    return {
      left: `${margin}px`,
      right: `${margin}px`,
      bottom: `${Math.round(bottom)}px`,
      width: 'auto',
    };
  }
  const effectiveWidth = Math.min(widthPx, Math.max(200, window.innerWidth - margin * 2));
  const centerX = rect.left + rect.width / 2;
  const left = Math.min(
    Math.max(margin, centerX - effectiveWidth / 2),
    Math.max(margin, window.innerWidth - effectiveWidth - margin),
  );
  return {
    left: `${Math.round(left)}px`,
    bottom: `${Math.round(bottom)}px`,
  };
}

function closeAllPopovers(): void {
  if (supportsNativePopover) {
    for (const key of ['activity', 'usage', 'context'] as DockPopoverKey[]) {
      const el = popoverRefs.value[key] as (HTMLElement & { hidePopover?: () => void }) | null;
      if (el && typeof el.hidePopover === 'function') {
        try {
          el.hidePopover();
        } catch {
          // Ignore if already closed
        }
      }
    }
  }
  openPopover.value = null;
  fallbackStyle.value = {};
}

function toggleDockPopover(key: DockPopoverKey): void {
  const target = popoverRefs.value[key] as
    | (HTMLElement & { showPopover?: () => void; hidePopover?: () => void })
    | null;

  if (supportsNativePopover && target && typeof target.showPopover === 'function') {
    if (openPopover.value === key) {
      target.hidePopover?.();
      openPopover.value = null;
      return;
    }
    if (!supportsAnchorPositioning() || isCompactViewport()) {
      fallbackStyle.value = computeFallbackCoords(key, key === 'context' ? 288 : 256);
    } else {
      fallbackStyle.value = {};
    }
    try {
      target.showPopover();
      openPopover.value = key;
    } catch {
      openPopover.value = openPopover.value === key ? null : key;
    }
    return;
  }

  // Fallback for environments without native Popover API (e.g. Happy-DOM unit tests)
  if (openPopover.value === key) {
    openPopover.value = null;
    fallbackStyle.value = {};
  } else {
    openPopover.value = key;
    fallbackStyle.value = computeFallbackCoords(key, key === 'context' ? 288 : 256);
  }
}

function handleNativeToggle(key: DockPopoverKey, event: Event): void {
  const toggleEvent = event as Event & { newState?: string };
  if (toggleEvent.newState === 'open') {
    openPopover.value = key;
  } else if (toggleEvent.newState === 'closed' && openPopover.value === key) {
    openPopover.value = null;
  }
}

function getTriggerStyle(key: DockPopoverKey): Record<string, string> {
  return {
    'anchor-name': ANCHOR_NAMES[key],
    color: openPopover.value === key ? 'var(--wa-text-primary)' : 'var(--wa-text-muted)',
  };
}

function getPopoverStyle(key: DockPopoverKey): Record<string, string> {
  const style: Record<string, string> = {
    'position-anchor': ANCHOR_NAMES[key],
  };
  if (openPopover.value === key && Object.keys(fallbackStyle.value).length > 0) {
    Object.assign(style, fallbackStyle.value);
  }
  if (!supportsNativePopover) {
    style.display = openPopover.value === key ? 'block' : 'none';
    style.position = 'fixed';
    style.zIndex = '60';
  }
  return style;
}

function handleFallbackDocumentClick(event: MouseEvent): void {
  if (supportsNativePopover || openPopover.value === null) return;
  const target = event.target as Node | null;
  if (target && dockRootRef.value?.contains(target)) return;
  openPopover.value = null;
}

function handleFallbackKeydown(event: KeyboardEvent): void {
  if (supportsNativePopover || openPopover.value === null) return;
  if (event.key === 'Escape') {
    openPopover.value = null;
  }
}

watch(
  () => conversationStore.activeConversationId,
  () => {
    closeAllPopovers();
  },
);

onMounted(() => {
  if (!supportsNativePopover && typeof document !== 'undefined') {
    document.addEventListener('click', handleFallbackDocumentClick);
    document.addEventListener('keydown', handleFallbackKeydown);
  }
});

onBeforeUnmount(() => {
  if (!supportsNativePopover && typeof document !== 'undefined') {
    document.removeEventListener('click', handleFallbackDocumentClick);
    document.removeEventListener('keydown', handleFallbackKeydown);
  }
});
</script>

<template>
  <div ref="dockRootRef" class="flex min-h-5 items-center justify-center">
    <div
      v-if="hasAnyPill && telemetry"
      data-testid="session-stats-dock"
      class="wa-tabular-nums flex max-w-full flex-nowrap items-center justify-center gap-x-1 overflow-x-auto text-[11px] sm:gap-x-3 sm:text-[11.5px]"
      style="color: var(--wa-text-muted)"
    >
      <!-- Pill 1: 会话统计 -->
      <template v-if="showActivityPill">
        <button
          :ref="(el) => setTriggerRef('activity', el as Element | null)"
          type="button"
          data-testid="stats-pill-activity"
          aria-haspopup="dialog"
          aria-controls="stats-popover-activity"
          :aria-expanded="openPopover === 'activity'"
          class="inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-lg px-1.5 py-0.5 transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06] sm:gap-1.5 sm:px-2"
          :style="getTriggerStyle('activity')"
          @click="toggleDockPopover('activity')"
        >
          <Gauge class="h-3.5 w-3.5 shrink-0 opacity-80" aria-hidden="true" />
          <span>{{ telemetry.turns }} 轮 {{ telemetry.steps }} 步</span>
          <span v-if="tps !== null && tps > 0" class="hidden items-center gap-1.5 sm:inline-flex">
            <span class="opacity-60">·</span>
            <span>{{ tps }} tok/s</span>
          </span>
        </button>

        <div
          :ref="(el) => setPopoverRef('activity', el as Element | null)"
          id="stats-popover-activity"
          popover="auto"
          role="dialog"
          aria-label="会话统计明细"
          data-testid="stats-popover-activity"
          :data-open="openPopover === 'activity' ? 'true' : 'false'"
          class="wa-telemetry-popover w-[min(16rem,calc(100vw-1.5rem))]"
          :style="getPopoverStyle('activity')"
          @toggle="handleNativeToggle('activity', $event)"
        >
          <div class="p-3.5 text-xs">
            <div class="mb-2.5 flex items-center justify-between">
              <span class="font-semibold" style="color: var(--wa-text-primary)">会话统计</span>
              <span class="text-[11px]" style="color: var(--wa-text-muted)">
                {{ telemetry.turns }} 轮 · {{ telemetry.steps }} 步
              </span>
            </div>

            <div
              v-if="activityRows.length > 0"
              class="space-y-2 border-t pt-2.5"
              style="border-color: var(--wa-border)"
            >
              <div
                v-for="row in activityRows"
                :key="row.key"
                :data-testid="`stats-activity-row-${row.key}`"
                class="flex items-center justify-between gap-3"
              >
                <span style="color: var(--wa-text-secondary)">{{ row.label }}</span>
                <span class="font-medium" style="color: var(--wa-text-primary)">
                  {{ row.value }}
                </span>
              </div>
            </div>

            <p
              v-else
              class="border-t pt-2.5 text-[11px]"
              style="border-color: var(--wa-border); color: var(--wa-text-muted)"
            >
              暂无细项耗时采样数据
            </p>
          </div>
        </div>
      </template>

      <!-- Pill 2: Token 用量 -->
      <template v-if="showUsagePill">
        <button
          :ref="(el) => setTriggerRef('usage', el as Element | null)"
          type="button"
          data-testid="stats-pill-usage"
          aria-haspopup="dialog"
          aria-controls="stats-popover-usage"
          :aria-expanded="openPopover === 'usage'"
          class="inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-lg px-1.5 py-0.5 transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06] sm:gap-1.5 sm:px-2"
          :style="getTriggerStyle('usage')"
          @click="toggleDockPopover('usage')"
        >
          <Database class="h-3.5 w-3.5 shrink-0 opacity-80" aria-hidden="true" />
          <span>{{ formatCompactTokens(telemetry.totalTokens) }} tok</span>
          <template v-if="cacheHitPercent !== null">
            <span class="opacity-60">·</span>
            <span><span class="hidden sm:inline">缓存</span>命中 {{ cacheHitPercent }}%</span>
          </template>
        </button>

        <div
          :ref="(el) => setPopoverRef('usage', el as Element | null)"
          id="stats-popover-usage"
          popover="auto"
          role="dialog"
          aria-label="Token 用量明细"
          data-testid="stats-popover-usage"
          :data-open="openPopover === 'usage' ? 'true' : 'false'"
          class="wa-telemetry-popover w-[min(16rem,calc(100vw-1.5rem))]"
          :style="getPopoverStyle('usage')"
          @toggle="handleNativeToggle('usage', $event)"
        >
          <div class="p-3.5 text-xs">
            <div class="mb-2.5 flex items-center justify-between gap-3">
              <span class="font-semibold" style="color: var(--wa-text-primary)">Token 用量</span>
              <span
                data-testid="stats-usage-total"
                class="font-semibold"
                style="color: var(--wa-text-primary)"
              >
                {{ formatExactTokens(telemetry.totalTokens) }}
              </span>
            </div>

            <div class="space-y-2 border-t pt-2.5" style="border-color: var(--wa-border)">
              <div
                v-if="cacheHitPercent !== null"
                data-testid="stats-usage-cache-hit"
                class="flex items-center justify-between gap-3"
              >
                <span style="color: var(--wa-text-secondary)">缓存命中</span>
                <span class="font-medium" style="color: var(--wa-text-primary)">
                  {{ cacheHitPercent }}%
                </span>
              </div>

              <div data-testid="stats-usage-uncached" class="flex items-center justify-between gap-3">
                <span style="color: var(--wa-text-secondary)">未缓存输入</span>
                <span class="font-medium" style="color: var(--wa-text-primary)">
                  {{ formatExactTokens(telemetry.uncachedInputTokens) }}
                </span>
              </div>

              <div data-testid="stats-usage-cache-read" class="flex items-center justify-between gap-3">
                <span style="color: var(--wa-text-secondary)">缓存读取</span>
                <span class="font-medium" style="color: var(--wa-text-primary)">
                  {{ formatExactTokens(telemetry.cacheReadTokens) }}
                </span>
              </div>

              <div
                v-if="telemetry.cacheWriteTokens > 0"
                data-testid="stats-usage-cache-write"
                class="flex items-center justify-between gap-3"
              >
                <span style="color: var(--wa-text-secondary)">缓存写入</span>
                <span class="font-medium" style="color: var(--wa-text-primary)">
                  {{ formatExactTokens(telemetry.cacheWriteTokens) }}
                </span>
              </div>

              <div data-testid="stats-usage-output" class="flex items-center justify-between gap-3">
                <span style="color: var(--wa-text-secondary)">输出</span>
                <span class="font-medium" style="color: var(--wa-text-primary)">
                  {{ formatExactTokens(telemetry.outputTokens) }}
                </span>
              </div>
            </div>
          </div>
        </div>
      </template>

      <!-- Pill 3: 上下文占用 -->
      <template v-if="showContextPill && contextMetrics">
        <button
          :ref="(el) => setTriggerRef('context', el as Element | null)"
          type="button"
          data-testid="stats-pill-context"
          aria-haspopup="dialog"
          aria-controls="stats-popover-context"
          :aria-expanded="openPopover === 'context'"
          class="inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-lg px-1.5 py-0.5 transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06] sm:gap-1.5 sm:px-2"
          :style="getTriggerStyle('context')"
          @click="toggleDockPopover('context')"
        >
          <svg
            width="14"
            height="14"
            viewBox="0 0 14 14"
            aria-hidden="true"
            class="shrink-0 -rotate-90"
          >
            <circle
              cx="7"
              cy="7"
              :r="RING_RADIUS"
              fill="none"
              stroke="var(--wa-border-strong)"
              stroke-width="1.6"
            />
            <circle
              cx="7"
              cy="7"
              :r="RING_RADIUS"
              fill="none"
              :stroke="contextRingStrokeColor"
              stroke-width="1.6"
              stroke-linecap="round"
              :stroke-dasharray="RING_CIRCUMFERENCE"
              :stroke-dashoffset="contextRingDashOffset"
            />
          </svg>
          <span>{{ contextMetrics.percent }}%</span>
        </button>

        <div
          :ref="(el) => setPopoverRef('context', el as Element | null)"
          id="stats-popover-context"
          popover="auto"
          role="dialog"
          aria-label="上下文占用明细"
          data-testid="stats-popover-context"
          :data-open="openPopover === 'context' ? 'true' : 'false'"
          class="wa-telemetry-popover w-[min(18rem,calc(100vw-1.5rem))]"
          :style="getPopoverStyle('context')"
          @toggle="handleNativeToggle('context', $event)"
        >
          <div class="p-3.5 text-xs">
            <div class="mb-2.5 flex items-center justify-between gap-2">
              <span
                data-testid="stats-context-percent-title"
                class="font-semibold"
                style="color: var(--wa-text-primary)"
              >
                上下文已用 {{ contextMetrics.percent }}%
              </span>
              <span data-testid="stats-context-ratio" style="color: var(--wa-text-muted)">
                ~{{ formatCompactTokens(contextMetrics.usedTokens) }} /
                {{ formatCompactTokens(contextMetrics.contextWindow) }}
              </span>
            </div>

            <!-- 3-segment stacked bar anchored on provider-reported percent -->
            <div
              data-testid="stats-context-bar"
              class="mb-3 flex h-2 w-full overflow-hidden rounded-full"
              style="background-color: var(--wa-bg-subtle)"
            >
              <div
                v-for="seg in contextMetrics.segments"
                :key="seg.key"
                :data-testid="`stats-context-seg-${seg.key}`"
                class="h-full transition-[width] duration-200"
                :style="{
                  width: `${seg.widthPercent.toFixed(2)}%`,
                  backgroundColor: seg.color,
                }"
              />
            </div>

            <!-- Strictly 3 breakdown legend items matching DSH Screenshot 1 -->
            <div class="space-y-2 border-t pt-2.5" style="border-color: var(--wa-border)">
              <div data-testid="stats-context-row-system" class="flex items-center justify-between gap-3">
                <span class="inline-flex items-center gap-2" style="color: var(--wa-text-secondary)">
                  <span class="h-2 w-2 rounded-full" style="background-color: #9ca3af" aria-hidden="true" />
                  <span>系统提示词</span>
                </span>
                <span class="font-medium" style="color: var(--wa-text-primary)">
                  ~{{ formatCompactTokens(contextMetrics.systemTokens) }}
                </span>
              </div>

              <div data-testid="stats-context-row-tools" class="flex items-center justify-between gap-3">
                <span class="inline-flex items-center gap-2" style="color: var(--wa-text-secondary)">
                  <span class="h-2 w-2 rounded-full" style="background-color: #a855f7" aria-hidden="true" />
                  <span>工具定义</span>
                </span>
                <span class="font-medium" style="color: var(--wa-text-primary)">
                  ~{{ formatCompactTokens(contextMetrics.toolsTokens) }}
                </span>
              </div>

              <div data-testid="stats-context-row-messages" class="flex items-center justify-between gap-3">
                <span class="inline-flex items-center gap-2" style="color: var(--wa-text-secondary)">
                  <span class="h-2 w-2 rounded-full" style="background-color: #3b82f6" aria-hidden="true" />
                  <span>对话消息</span>
                </span>
                <span class="font-medium" style="color: var(--wa-text-primary)">
                  ~{{ formatCompactTokens(contextMetrics.messageTokens) }}
                </span>
              </div>
            </div>
          </div>
        </div>
      </template>
    </div>

    <p
      v-else
      data-testid="composer-default-hint"
      class="text-center text-[11px]"
      style="color: var(--wa-text-muted)"
    >
      内容由 AI 生成，请仔细甄别 · Enter 发送，Shift+Enter 换行
    </p>
  </div>
</template>
