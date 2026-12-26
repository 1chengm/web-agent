<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { Check, ChevronDown, Cpu, Plus, Sparkles } from 'lucide-vue-next';
import { PLATFORM_MODEL_REF, useModelStore } from '@/stores/model';
import { formatCompactTokens } from '@/utils/telemetry';

const emit = defineEmits<{
  (e: 'manage-providers'): void;
}>();

const modelStore = useModelStore();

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

const currentLabel = computed(() => {
  const opt = modelStore.activeOption;
  if (!opt) return '默认模型';
  if (opt.platformManaged) {
    return opt.label || opt.modelId;
  }
  const group = modelStore.activeGroupName;
  return group ? `${group} · ${opt.label}` : opt.label;
});

const isCustomActive = computed(() =>
  Boolean(modelStore.activeOption && !modelStore.activeOption.platformManaged),
);

const quotaSummaryText = computed(() => {
  const q = modelStore.quota;
  if (!q) return null;
  if (q.unlimited) return '无限额度';
  return `剩余 ${formatCompactTokens(q.availableAmount)}`;
});

function isCompactViewport(): boolean {
  return typeof window !== 'undefined' && window.innerWidth < 640;
}

function computeFallbackCoords(): Record<string, string> {
  const trigger = triggerRef.value;
  if (!trigger || typeof window === 'undefined') return {};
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
  const widthPx = 288;
  const left = Math.min(
    Math.max(margin, rect.right - widthPx),
    Math.max(margin, window.innerWidth - widthPx - margin),
  );
  return {
    left: `${Math.round(left)}px`,
    bottom: `${Math.round(bottom)}px`,
  };
}

function openMenu(): void {
  void modelStore.loadAvailableModels();
  void modelStore.loadQuota();
  if (!supportsAnchorPositioning() || isCompactViewport()) {
    fallbackStyle.value = computeFallbackCoords();
  } else {
    fallbackStyle.value = {};
  }
  const el = popoverRef.value;
  if (supportsNativePopover && el && typeof el.showPopover === 'function') {
    try {
      if (!el.matches(':popover-open')) {
        el.showPopover();
      }
      isOpen.value = true;
      return;
    } catch {
      // Fall back to reactive display
    }
  }
  isOpen.value = true;
}

function closeMenu(): void {
  const el = popoverRef.value;
  if (supportsNativePopover && el && typeof el.hidePopover === 'function') {
    try {
      if (el.matches(':popover-open')) {
        el.hidePopover();
      }
    } catch {
      // Ignore
    }
  }
  isOpen.value = false;
}

function toggleMenu(): void {
  if (isOpen.value) {
    closeMenu();
  } else {
    openMenu();
  }
}

function handleToggleEvent(event: Event): void {
  const toggleEvt = event as ToggleEvent;
  isOpen.value = toggleEvt.newState === 'open';
}

async function handleSelect(modelRef: string): Promise<void> {
  closeMenu();
  if (modelRef === modelStore.selectedModelRef) return;
  try {
    await modelStore.selectModel(modelRef);
  } catch {
    // Store already rolls back on failure
  }
}

function handleManageClick(): void {
  closeMenu();
  emit('manage-providers');
}

function handleDocClick(event: MouseEvent): void {
  if (supportsNativePopover || !isOpen.value) return;
  const target = event.target as Node | null;
  if (
    target &&
    !triggerRef.value?.contains(target) &&
    !popoverRef.value?.contains(target)
  ) {
    closeMenu();
  }
}

function handleResize(): void {
  if (!isOpen.value) return;
  if (!supportsAnchorPositioning() || isCompactViewport()) {
    fallbackStyle.value = computeFallbackCoords();
  } else {
    fallbackStyle.value = {};
  }
}

onMounted(() => {
  void modelStore.loadAvailableModels();
  void modelStore.loadQuota();
  if (typeof document !== 'undefined') {
    document.addEventListener('click', handleDocClick);
  }
  if (typeof window !== 'undefined') {
    window.addEventListener('resize', handleResize);
  }
});

onBeforeUnmount(() => {
  if (typeof document !== 'undefined') {
    document.removeEventListener('click', handleDocClick);
  }
  if (typeof window !== 'undefined') {
    window.removeEventListener('resize', handleResize);
  }
});
</script>

<template>
  <div class="relative inline-flex items-center">
    <button
      ref="triggerRef"
      type="button"
      data-testid="model-selector-trigger"
      :aria-expanded="isOpen"
      :aria-label="`切换对话模型：${currentLabel}`"
      :title="`切换对话模型：${currentLabel}`"
      class="wa-model-anchor inline-flex h-8 shrink-0 items-center gap-1 whitespace-nowrap rounded-full px-2 text-xs font-medium transition hover:bg-black/[0.05] dark:hover:bg-white/[0.07] sm:max-w-[190px] sm:px-2.5"
      style="color: var(--wa-text-secondary)"
      @click="toggleMenu"
    >
      <Cpu
        v-if="isCustomActive"
        class="h-3.5 w-3.5 shrink-0 text-amber-600 dark:text-amber-400"
        aria-hidden="true"
      />
      <Sparkles
        v-else
        class="h-3.5 w-3.5 shrink-0 text-emerald-500 sm:hidden"
        aria-hidden="true"
      />
      <span data-testid="model-selector-label" class="hidden truncate sm:inline">{{ currentLabel }}</span>
      <ChevronDown class="h-3 w-3 shrink-0 opacity-70" aria-hidden="true" />
    </button>

    <div
      ref="popoverRef"
      popover="auto"
      data-testid="model-selector-popover"
      class="wa-model-popover w-[min(18rem,calc(100vw-1.5rem))] rounded-2xl border p-2 shadow-xl wa-elevated"
      :class="!supportsNativePopover && !isOpen ? 'hidden' : ''"
      :style="fallbackStyle"
      @toggle="handleToggleEvent"
    >
      <!-- Group 1: Platform Default -->
      <div class="px-2 pt-1 pb-1 text-[10.5px] font-semibold uppercase tracking-wide" style="color: var(--wa-text-muted)">
        平台默认
      </div>
      <button
        type="button"
        data-testid="model-option-platform"
        class="flex w-full items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left text-xs transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06]"
        @click="handleSelect(PLATFORM_MODEL_REF)"
      >
        <div class="min-w-0 flex-1">
          <div class="flex items-center gap-1.5">
            <Sparkles class="h-3.5 w-3.5 shrink-0 text-emerald-500" aria-hidden="true" />
            <span class="truncate font-medium" style="color: var(--wa-text-primary)">
              {{ modelStore.available?.platformDefault?.label || '平台默认模型' }}
            </span>
          </div>
          <p v-if="quotaSummaryText" class="mt-0.5 pl-5 text-[10.5px]" style="color: var(--wa-text-muted)">
            {{ quotaSummaryText }}
          </p>
        </div>
        <Check
          v-if="modelStore.selectedModelRef === PLATFORM_MODEL_REF"
          class="h-3.5 w-3.5 shrink-0"
          style="color: var(--wa-brand)"
          aria-hidden="true"
        />
      </button>

      <!-- Group 2+: Custom Providers -->
      <template v-if="modelStore.available && modelStore.available.customGroups.length > 0">
        <div class="my-1.5 border-t" style="border-color: var(--wa-border)" />
        <div class="max-h-56 space-y-1.5 overflow-y-auto pr-0.5">
          <div
            v-for="group in modelStore.available.customGroups"
            :key="group.providerId"
          >
            <div class="flex items-center justify-between px-2 py-0.5 text-[10.5px] font-semibold" style="color: var(--wa-text-muted)">
              <span class="truncate">{{ group.displayName }}</span>
              <span class="shrink-0 rounded px-1 py-0.5 text-[9.5px] bg-emerald-500/10 text-emerald-600 dark:text-emerald-400">
                免配额
              </span>
            </div>
            <button
              v-for="opt in group.models"
              :key="opt.modelRef"
              type="button"
              :data-testid="`model-option-${opt.modelId}`"
              class="flex w-full items-center justify-between gap-2 rounded-xl px-2.5 py-1.5 text-left text-xs transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06]"
              @click="handleSelect(opt.modelRef)"
            >
              <span class="truncate" style="color: var(--wa-text-primary)">
                {{ opt.label }}
              </span>
              <Check
                v-if="modelStore.selectedModelRef === opt.modelRef"
                class="h-3.5 w-3.5 shrink-0"
                style="color: var(--wa-brand)"
                aria-hidden="true"
              />
            </button>
          </div>
        </div>
      </template>

      <!-- Footer: Manage Providers Shortcut -->
      <div class="mt-1.5 border-t pt-1.5" style="border-color: var(--wa-border)">
        <button
          type="button"
          data-testid="model-selector-manage-btn"
          class="flex w-full items-center gap-1.5 rounded-xl px-2.5 py-1.5 text-xs font-medium transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06]"
          style="color: var(--wa-brand-text)"
          @click="handleManageClick"
        >
          <Plus class="h-3.5 w-3.5" aria-hidden="true" />
          <span>管理模型供应商</span>
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.wa-model-anchor {
  anchor-name: --composer-model-selector;
}

.wa-model-popover {
  border-color: var(--wa-border);
  position: fixed;
  z-index: 60;
  inset: auto;
  margin: 0;
}

@media (min-width: 640px) {
  @supports (position-area: block-start) {
    .wa-model-popover[popover] {
      position-anchor: --composer-model-selector;
      position-area: block-start span-inline-start;
      position-try-fallbacks: flip-block, flip-inline, flip-block flip-inline;
      inset: auto;
      margin: 0 0 8px 0;
    }
  }
}
</style>
