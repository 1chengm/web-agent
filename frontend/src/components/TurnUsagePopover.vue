<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { Database } from 'lucide-vue-next';
import type { UsagePayload } from '@/types/sse';
import {
  extractTurnTokenBuckets,
  formatCompactTokens,
  formatDurationZh,
  formatExactTokens,
} from '@/utils/telemetry';

const props = withDefaults(
  defineProps<{
    usage: UsagePayload;
    anchorId: string;
    closeSignal?: number;
  }>(),
  {
    closeSignal: 0,
  },
);

const rootRef = ref<HTMLElement | null>(null);
const triggerRef = ref<HTMLButtonElement | null>(null);
const popoverRef = ref<HTMLElement | null>(null);
const isOpen = ref(false);
const fallbackStyle = ref<Record<string, string>>({});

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

const safeAnchorToken = computed(() =>
  props.anchorId.replace(/[^a-zA-Z0-9_-]/g, '-'),
);
const anchorName = computed(() => `--turn-usage-anchor-${safeAnchorToken.value}`);
const popoverId = computed(() => `turn-usage-popover-${safeAnchorToken.value}`);

const buckets = computed(() => extractTurnTokenBuckets(props.usage));
const stepCount = computed(() =>
  Math.max(0, Math.round(props.usage.stepCount ?? props.usage.turnStats?.steps ?? 0)),
);

function closePopover(): void {
  if (!isOpen.value) return;
  if (supportsNativePopover) {
    const el = popoverRef.value as (HTMLElement & { hidePopover?: () => void }) | null;
    try {
      el?.hidePopover?.();
    } catch {
      // Ignore if already closed
    }
  }
  isOpen.value = false;
  fallbackStyle.value = {};
}

function computeFallbackCoords(): Record<string, string> {
  const trigger = triggerRef.value;
  if (!trigger || typeof window === 'undefined') {
    return {};
  }
  const rect = trigger.getBoundingClientRect();
  const widthPx = 256;
  const margin = 12;
  const left = Math.min(
    Math.max(margin, rect.right - widthPx),
    Math.max(margin, window.innerWidth - widthPx - margin),
  );
  const bottom = Math.max(margin, window.innerHeight - rect.top + 6);
  return {
    left: `${Math.round(left)}px`,
    bottom: `${Math.round(bottom)}px`,
  };
}

function togglePopover(): void {
  const target = popoverRef.value as
    | (HTMLElement & { showPopover?: () => void; hidePopover?: () => void })
    | null;

  if (supportsNativePopover && target && typeof target.showPopover === 'function') {
    if (isOpen.value) {
      target.hidePopover?.();
      isOpen.value = false;
      return;
    }
    fallbackStyle.value = supportsAnchorPositioning() ? {} : computeFallbackCoords();
    try {
      target.showPopover();
      isOpen.value = true;
    } catch {
      isOpen.value = !isOpen.value;
    }
    return;
  }

  isOpen.value = !isOpen.value;
  fallbackStyle.value = isOpen.value ? computeFallbackCoords() : {};
}

function handleNativeToggle(event: Event): void {
  const toggleEvent = event as Event & { newState?: string };
  isOpen.value = toggleEvent.newState === 'open';
}

const triggerStyle = computed<Record<string, string>>(() => ({
  'anchor-name': anchorName.value,
  color: isOpen.value ? 'var(--wa-text-primary)' : 'var(--wa-text-muted)',
}));

const popoverStyle = computed<Record<string, string>>(() => {
  const style: Record<string, string> = {
    'position-anchor': anchorName.value,
  };
  if (isOpen.value && Object.keys(fallbackStyle.value).length > 0) {
    Object.assign(style, fallbackStyle.value);
  }
  if (!supportsNativePopover) {
    style.display = isOpen.value ? 'block' : 'none';
    style.position = 'fixed';
    style.zIndex = '60';
  }
  return style;
});

function handleFallbackDocumentClick(event: MouseEvent): void {
  if (supportsNativePopover || !isOpen.value) return;
  const target = event.target as Node | null;
  if (target && rootRef.value?.contains(target)) return;
  isOpen.value = false;
}

function handleFallbackKeydown(event: KeyboardEvent): void {
  if (supportsNativePopover || !isOpen.value) return;
  if (event.key === 'Escape') {
    isOpen.value = false;
  }
}

watch(
  () => props.closeSignal,
  () => {
    closePopover();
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
  <span ref="rootRef" class="wa-tabular-nums inline-flex items-center">
    <button
      ref="triggerRef"
      type="button"
      data-testid="turn-usage-trigger"
      aria-haspopup="dialog"
      :aria-controls="popoverId"
      :aria-expanded="isOpen"
      title="查看本轮 Token 用量明细"
      class="inline-flex min-h-6.5 items-center gap-1 rounded-lg px-2 py-0.5 text-[11px] transition hover:bg-black/[0.05] dark:hover:bg-white/[0.06]"
      :style="triggerStyle"
      @click="togglePopover"
    >
      <Database class="h-3 w-3 shrink-0 opacity-75" aria-hidden="true" />
      <span>用量 {{ formatCompactTokens(buckets.totalTokens) }} tok</span>
    </button>

    <div
      ref="popoverRef"
      :id="popoverId"
      popover="auto"
      role="dialog"
      aria-label="本轮 Token 用量明细"
      data-testid="turn-usage-popover"
      :data-open="isOpen ? 'true' : 'false'"
      class="wa-telemetry-popover wa-turn-usage-popover w-64 text-left"
      :style="popoverStyle"
      @toggle="handleNativeToggle"
    >
      <div class="p-3.5 text-xs">
        <div class="mb-2.5 flex items-center justify-between gap-3">
          <span class="font-semibold" style="color: var(--wa-text-primary)">Token 用量</span>
          <span
            data-testid="turn-usage-total"
            class="font-semibold"
            style="color: var(--wa-text-primary)"
          >
            {{ formatExactTokens(buckets.totalTokens) }}
          </span>
        </div>

        <div class="space-y-2 border-t pt-2.5" style="border-color: var(--wa-border)">
          <div
            v-if="buckets.cacheHitPercent !== null"
            data-testid="turn-usage-cache-hit"
            class="flex items-center justify-between gap-3"
          >
            <span style="color: var(--wa-text-secondary)">缓存命中</span>
            <span class="font-medium" style="color: var(--wa-text-primary)">
              {{ buckets.cacheHitPercent }}%
            </span>
          </div>

          <div data-testid="turn-usage-uncached" class="flex items-center justify-between gap-3">
            <span style="color: var(--wa-text-secondary)">未缓存输入</span>
            <span class="font-medium" style="color: var(--wa-text-primary)">
              {{ formatExactTokens(buckets.uncachedInputTokens) }}
            </span>
          </div>

          <div data-testid="turn-usage-cache-read" class="flex items-center justify-between gap-3">
            <span style="color: var(--wa-text-secondary)">缓存读取</span>
            <span class="font-medium" style="color: var(--wa-text-primary)">
              {{ formatExactTokens(buckets.cacheReadTokens) }}
            </span>
          </div>

          <div
            v-if="buckets.cacheWriteTokens > 0"
            data-testid="turn-usage-cache-write"
            class="flex items-center justify-between gap-3"
          >
            <span style="color: var(--wa-text-secondary)">缓存写入</span>
            <span class="font-medium" style="color: var(--wa-text-primary)">
              {{ formatExactTokens(buckets.cacheWriteTokens) }}
            </span>
          </div>

          <div data-testid="turn-usage-output" class="flex items-center justify-between gap-3">
            <span style="color: var(--wa-text-secondary)">输出</span>
            <span class="font-medium" style="color: var(--wa-text-primary)">
              {{ formatExactTokens(buckets.outputTokens) }}
            </span>
          </div>

          <div
            v-if="buckets.reasoningTokens > 0"
            data-testid="turn-usage-reasoning"
            class="flex items-center justify-between gap-3 text-[11px]"
          >
            <span style="color: var(--wa-text-muted)">其中深度思考</span>
            <span style="color: var(--wa-text-secondary)">
              {{ formatExactTokens(buckets.reasoningTokens) }}
            </span>
          </div>
        </div>

        <div
          v-if="usage.elapsedMs > 0 || stepCount > 0"
          class="mt-2.5 flex items-center justify-between border-t pt-2 text-[11px]"
          style="border-color: var(--wa-border); color: var(--wa-text-muted)"
        >
          <span>本轮耗时</span>
          <span>
            <template v-if="usage.elapsedMs > 0">{{ formatDurationZh(usage.elapsedMs) }}</template>
            <template v-if="usage.elapsedMs > 0 && stepCount > 0"> · </template>
            <template v-if="stepCount > 0">{{ stepCount }} 步</template>
          </span>
        </div>
      </div>
    </div>
  </span>
</template>
