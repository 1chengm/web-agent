<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import {
  AlertCircle,
  Check,
  CheckCircle2,
  ChevronDown,
  Code2,
  Copy,
  Download,
  ExternalLink,
  Eye,
  Globe,
  Loader2,
  Maximize2,
  Minimize2,
  Monitor,
  MousePointerClick,
  RefreshCw,
  Rocket,
  RotateCcw,
  ShieldCheck,
  Smartphone,
  Tablet,
  X,
} from 'lucide-vue-next';
import { useCanvasShell } from '@/composables/useCanvasShell';
import { useAuthStore } from '@/stores/auth';
import { useSelectionStore } from '@/stores/selection';
import { useSiteStore } from '@/stores/site';
import {
  createPreviewInspector,
  type PreviewInspectorController,
} from '@/utils/previewInspector';
import CodeViewer from './CodeViewer.vue';

type PreviewViewport = 'desktop' | 'tablet' | 'mobile';

const authStore = useAuthStore();
const siteStore = useSiteStore();
const selectionStore = useSelectionStore();
const { isCanvasFullscreen, toggleCanvasFullscreen, setCanvasFullscreen } = useCanvasShell();

const previewIframeRef = ref<HTMLIFrameElement | null>(null);
const inspectorUnavailable = ref(false);
let inspectorController: PreviewInspectorController | null = null;

const previewOrigin = computed<string | null>(() => {
  const raw = siteStore.activePreviewUrl;
  if (!raw || typeof window === 'undefined') return null;
  try {
    return new URL(raw, window.location.href).origin;
  } catch {
    return null;
  }
});

const canInspect = computed(
  () =>
    siteStore.activeTab === 'preview' &&
    siteStore.activePreviewUrl !== null &&
    siteStore.isViewingLatestVersion,
);

const inspectDisabledTooltip = computed(() => {
  if (!siteStore.isViewingLatestVersion) {
    return '请切回最新版以点选修改';
  }
  if (inspectorUnavailable.value) {
    return '当前预览页暂不支持元素点选检查';
  }
  return '开启后点击预览页中的任意元素以精准修改';
});

function detachInspector(): void {
  if (inspectorController) {
    inspectorController.detach();
    inspectorController = null;
  }
}

function attachInspectorIfReady(): void {
  detachInspector();
  inspectorUnavailable.value = false;

  const iframe = previewIframeRef.value;
  if (
    !iframe ||
    siteStore.activeTab !== 'preview' ||
    !siteStore.site ||
    siteStore.activePreviewVersion == null
  ) {
    return;
  }

  const controller = createPreviewInspector(iframe, {
    siteId: siteStore.site.id,
    version: siteStore.activePreviewVersion,
    targetOrigin: previewOrigin.value,
    onSelect: (target) => {
      selectionStore.toggleTarget(target);
    },
    onEscape: () => {
      selectionStore.setInspectMode(false);
    },
    onError: () => {
      inspectorUnavailable.value = true;
      selectionStore.setInspectMode(false);
    },
  });

  if (!controller) {
    return;
  }

  inspectorController = controller;
  controller.setInspectActive(selectionStore.inspectMode && canInspect.value);
  controller.syncSelections(selectionStore.targets);
}

function handleIframeLoad(): void {
  attachInspectorIfReady();
}

watch(
  () => siteStore.isViewingLatestVersion,
  (isLatest) => {
    if (!isLatest && selectionStore.inspectMode) {
      selectionStore.setInspectMode(false);
    }
  },
);

watch(
  () => siteStore.activeTab,
  (tab) => {
    if (tab !== 'preview') {
      selectionStore.setInspectMode(false);
      detachInspector();
    }
  },
);

watch(
  () => [siteStore.activePreviewUrl, siteStore.previewRefreshNonce],
  () => {
    detachInspector();
    inspectorUnavailable.value = false;
  },
);

watch(
  () => selectionStore.inspectMode,
  (active) => {
    if (active && !canInspect.value) {
      selectionStore.setInspectMode(false);
      return;
    }
    if (active && !inspectorController && previewIframeRef.value) {
      attachInspectorIfReady();
    }
    inspectorController?.setInspectActive(active && canInspect.value);
  },
);

watch(
  () => selectionStore.targets,
  (targets) => {
    inspectorController?.syncSelections(targets);
  },
  { deep: true },
);

const versionMenuOpen = ref(false);
const versionDropdownRef = ref<HTMLElement | null>(null);
const versionTriggerRef = ref<HTMLButtonElement | null>(null);
const versionMenuRef = ref<HTMLElement | null>(null);

const rollbackMenuOpen = ref(false);
const rollbackDropdownRef = ref<HTMLElement | null>(null);
const rollbackTriggerRef = ref<HTMLButtonElement | null>(null);
const rollbackMenuRef = ref<HTMLElement | null>(null);

const previewViewport = ref<PreviewViewport>('desktop');
const urlCopied = ref(false);
const statusAnnouncement = ref('');

const viewportFrameClass = computed(() => {
  switch (previewViewport.value) {
    case 'tablet':
      return 'mx-auto my-4 flex h-[calc(100%-2rem)] w-full max-w-[768px] flex-col overflow-hidden rounded-2xl border shadow-2xl wa-elevated';
    case 'mobile':
      return 'mx-auto my-4 flex h-[calc(100%-2rem)] w-full max-w-[390px] flex-col overflow-hidden rounded-[28px] border shadow-2xl wa-elevated';
    default:
      return 'h-full w-full';
  }
});

const viewportDimensionLabel = computed(() => {
  if (previewViewport.value === 'tablet') return 'Tablet · 768px';
  if (previewViewport.value === 'mobile') return 'Mobile · 390px';
  return '';
});

function closeVersionMenu(restoreFocus = false): void {
  if (!versionMenuOpen.value) return;
  versionMenuOpen.value = false;
  if (restoreFocus) {
    versionTriggerRef.value?.focus();
  }
}

function closeRollbackMenu(restoreFocus = false): void {
  if (!rollbackMenuOpen.value) return;
  rollbackMenuOpen.value = false;
  if (restoreFocus) {
    rollbackTriggerRef.value?.focus();
  }
}

function toggleVersionMenu(): void {
  rollbackMenuOpen.value = false;
  versionMenuOpen.value = !versionMenuOpen.value;
}

function toggleRollbackMenu(): void {
  versionMenuOpen.value = false;
  rollbackMenuOpen.value = !rollbackMenuOpen.value;
}

function handleDocumentClick(event: MouseEvent): void {
  const target = event.target as Node | null;
  if (
    versionMenuOpen.value &&
    versionDropdownRef.value &&
    target &&
    !versionDropdownRef.value.contains(target)
  ) {
    versionMenuOpen.value = false;
  }
  if (
    rollbackMenuOpen.value &&
    rollbackDropdownRef.value &&
    target &&
    !rollbackDropdownRef.value.contains(target)
  ) {
    rollbackMenuOpen.value = false;
  }
}

function handleDocumentKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape') {
    if (versionMenuOpen.value) {
      event.stopPropagation();
      closeVersionMenu(true);
    } else if (rollbackMenuOpen.value) {
      event.stopPropagation();
      closeRollbackMenu(true);
    } else if (selectionStore.inspectMode) {
      event.stopPropagation();
      selectionStore.setInspectMode(false);
    } else if (isCanvasFullscreen.value) {
      event.stopPropagation();
      setCanvasFullscreen(false);
    }
  }
}

async function openVersionMenuByKeyboard(): Promise<void> {
  rollbackMenuOpen.value = false;
  if (!versionMenuOpen.value) {
    versionMenuOpen.value = true;
    await nextTick();
  }
  const activeOption =
    versionMenuRef.value?.querySelector<HTMLButtonElement>(
      'button[role="option"][aria-selected="true"]',
    ) ??
    versionMenuRef.value?.querySelector<HTMLButtonElement>(
      'button[role="option"]:not(:disabled)',
    );
  activeOption?.focus();
}

function handleVersionMenuKeydown(event: KeyboardEvent): void {
  if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) return;
  const items = Array.from(
    versionMenuRef.value?.querySelectorAll<HTMLButtonElement>(
      'button[role="option"]:not(:disabled)',
    ) ?? [],
  );
  if (items.length === 0) return;

  event.preventDefault();
  const current = items.indexOf(document.activeElement as HTMLButtonElement);
  let next = 0;
  if (event.key === 'Home') {
    next = 0;
  } else if (event.key === 'End') {
    next = items.length - 1;
  } else if (event.key === 'ArrowDown') {
    next = current < 0 ? 0 : (current + 1) % items.length;
  } else {
    next = current <= 0 ? items.length - 1 : current - 1;
  }
  items[next]?.focus();
}

async function openRollbackMenuByKeyboard(): Promise<void> {
  versionMenuOpen.value = false;
  if (!rollbackMenuOpen.value) {
    rollbackMenuOpen.value = true;
    await nextTick();
  }
  const firstItem = rollbackMenuRef.value?.querySelector<HTMLButtonElement>(
    'button[role="menuitem"]:not(:disabled)',
  );
  firstItem?.focus();
}

function handleMenuKeydown(event: KeyboardEvent): void {
  if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) return;
  const items = Array.from(
    rollbackMenuRef.value?.querySelectorAll<HTMLButtonElement>(
      'button[role="menuitem"]:not(:disabled)',
    ) ?? [],
  );
  if (items.length === 0) return;

  event.preventDefault();
  const current = items.indexOf(document.activeElement as HTMLButtonElement);
  let next = 0;
  if (event.key === 'Home') {
    next = 0;
  } else if (event.key === 'End') {
    next = items.length - 1;
  } else if (event.key === 'ArrowDown') {
    next = current < 0 ? 0 : (current + 1) % items.length;
  } else {
    next = current <= 0 ? items.length - 1 : current - 1;
  }
  items[next]?.focus();
}

function handleTablistKeydown(event: KeyboardEvent): void {
  if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') return;
  event.preventDefault();
  const nextTab = siteStore.activeTab === 'preview' ? 'code' : 'preview';
  siteStore.setActiveTab(nextTab);
}

async function copyPreviewUrl(): Promise<void> {
  if (!siteStore.activePreviewUrl) return;
  try {
    const fullUrl = new URL(siteStore.activePreviewUrl, window.location.origin).href;
    await navigator.clipboard?.writeText(fullUrl);
    urlCopied.value = true;
    statusAnnouncement.value = '预览链接已复制';
    setTimeout(() => {
      urlCopied.value = false;
    }, 1500);
  } catch {
    statusAnnouncement.value = '复制预览链接失败';
  }
}

function handleCloseCanvas(): void {
  setCanvasFullscreen(false);
  siteStore.toggleCanvas(false);
}

onMounted(() => {
  document.addEventListener('click', handleDocumentClick);
  document.addEventListener('keydown', handleDocumentKeydown);
});

onBeforeUnmount(() => {
  detachInspector();
  document.removeEventListener('click', handleDocumentClick);
  document.removeEventListener('keydown', handleDocumentKeydown);
});

const availableVersionNumbers = computed(() => {
  const nums = new Set<number>();
  if (siteStore.activePreviewVersion != null) {
    nums.add(siteStore.activePreviewVersion);
  }
  for (const v of siteStore.versions) {
    if (v.status !== 'FAILED' && v.status !== 'PENDING') {
      nums.add(v.version);
    }
  }
  return Array.from(nums).sort((a, b) => b - a);
});

function handleSelectVersion(version: number): void {
  versionMenuOpen.value = false;
  if (version !== siteStore.activePreviewVersion) {
    siteStore.selectPreviewVersion(
      version,
      undefined,
      authStore.user?.id ?? null,
      false,
    );
  }
}

async function handleRollback(version: number): Promise<void> {
  rollbackMenuOpen.value = false;
  await siteStore.rollbackToVersion(version);
}
</script>

<template>
  <div
    data-testid="webapp-canvas"
    class="flex h-full min-w-0 flex-1 flex-col wa-surface"
  >
    <!-- Single-Row Unified v0 / Lovable Style Chrome (z-20 keeps menus above iframe while below mobile sidebar z-50) -->
    <header
      role="toolbar"
      aria-label="Web 应用画布工具栏"
      class="relative z-20 flex min-h-11 shrink-0 flex-wrap items-center justify-between gap-2 border-b px-3 py-1.5 wa-glass-header"
    >
      <!-- Left: Segmented Preview/Code Switcher + Version Pill + Status -->
      <div class="flex min-w-0 items-center gap-2">
        <div
          role="tablist"
          aria-label="画布视图切换"
          class="inline-flex shrink-0 items-center gap-0.5 rounded-lg border p-0.5 wa-subtle"
          style="border-color: var(--wa-border)"
          @keydown="handleTablistKeydown"
        >
          <button
            type="button"
            role="tab"
            :aria-selected="siteStore.activeTab === 'preview'"
            data-testid="tab-preview"
            class="inline-flex min-h-6 items-center gap-1 rounded-md px-2.5 py-0.5 text-xs font-medium transition"
            :class="
              siteStore.activeTab === 'preview'
                ? 'wa-elevated shadow-2xs'
                : 'opacity-70 hover:opacity-100'
            "
            :style="
              siteStore.activeTab === 'preview'
                ? 'color: var(--wa-text-primary)'
                : 'color: var(--wa-text-secondary)'
            "
            @click="siteStore.setActiveTab('preview')"
          >
            <Eye class="h-3.5 w-3.5" aria-hidden="true" />
            <span>预览</span>
          </button>

          <button
            type="button"
            role="tab"
            :aria-selected="siteStore.activeTab === 'code'"
            data-testid="tab-code"
            class="inline-flex min-h-6 items-center gap-1 rounded-md px-2.5 py-0.5 text-xs font-medium transition"
            :class="
              siteStore.activeTab === 'code'
                ? 'wa-elevated shadow-2xs'
                : 'opacity-70 hover:opacity-100'
            "
            :style="
              siteStore.activeTab === 'code'
                ? 'color: var(--wa-text-primary)'
                : 'color: var(--wa-text-secondary)'
            "
            @click="siteStore.setActiveTab('code')"
          >
            <Code2 class="h-3.5 w-3.5" aria-hidden="true" />
            <span>代码</span>
          </button>
        </div>

        <span
          role="separator"
          aria-orientation="vertical"
          class="h-4 border-l"
          style="border-color: var(--wa-border)"
        />

        <!-- Version Dropdown -->
        <div
          v-if="availableVersionNumbers.length > 0"
          ref="versionDropdownRef"
          class="relative shrink-0"
        >
          <button
            id="canvas-version-trigger"
            ref="versionTriggerRef"
            type="button"
            data-testid="version-selector"
            aria-label="选择预览版本"
            aria-haspopup="listbox"
            :aria-expanded="versionMenuOpen"
            class="inline-flex min-h-7 items-center gap-1 rounded-lg border px-2 py-0.5 font-mono text-xs font-semibold transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06] wa-surface"
            style="color: var(--wa-text-primary)"
            @click="toggleVersionMenu"
            @keydown.down.prevent="openVersionMenuByKeyboard"
          >
            <span>v{{ siteStore.activePreviewVersion ?? availableVersionNumbers[0] }}</span>
            <ChevronDown
              class="h-3 w-3 opacity-60 transition-transform duration-150"
              :class="versionMenuOpen ? 'rotate-180' : ''"
              aria-hidden="true"
            />
          </button>

          <div
            v-if="versionMenuOpen"
            ref="versionMenuRef"
            data-testid="version-menu"
            role="listbox"
            aria-labelledby="canvas-version-trigger"
            class="absolute left-0 z-50 mt-1.5 w-44 rounded-xl border py-1.5 shadow-xl wa-elevated wa-dropdown-enter-left"
            @keydown="handleVersionMenuKeydown"
          >
            <div
              class="border-b px-3 py-1.5 text-[11px] font-semibold"
              style="border-color: var(--wa-border); color: var(--wa-text-muted)"
            >
              切换预览版本
            </div>
            <button
              v-for="ver in availableVersionNumbers"
              :key="ver"
              type="button"
              role="option"
              :aria-selected="ver === siteStore.activePreviewVersion"
              :data-testid="`version-option-v${ver}`"
              class="flex w-full items-center justify-between gap-2 px-3 py-1.5 text-left text-xs transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06]"
              :class="ver === siteStore.activePreviewVersion ? 'font-semibold' : ''"
              :style="
                ver === siteStore.activePreviewVersion
                  ? 'background-color: var(--wa-brand-soft); color: var(--wa-brand-text)'
                  : 'color: var(--wa-text-primary)'
              "
              @click="handleSelectVersion(ver)"
            >
              <span class="flex items-center gap-1.5 font-mono">
                <span>v{{ ver }}</span>
                <span
                  v-if="ver === siteStore.site?.currentVersion"
                  class="rounded-full bg-emerald-500/12 px-1.5 py-0.5 font-sans text-[10px] font-medium text-emerald-600 dark:text-emerald-400"
                >
                  线上
                </span>
              </span>
              <Check
                v-if="ver === siteStore.activePreviewVersion"
                class="h-3.5 w-3.5 shrink-0"
                aria-hidden="true"
              />
            </button>
          </div>
        </div>

        <!-- Compact Publish Status Badge -->
        <span
          data-testid="published-badge"
          class="hidden items-center gap-1 whitespace-nowrap rounded-full px-2 py-0.5 text-[11px] font-medium sm:inline-flex"
          :class="
            siteStore.site?.currentVersion != null
              ? 'bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
              : 'wa-subtle'
          "
          :style="
            siteStore.site?.currentVersion != null
              ? undefined
              : 'color: var(--wa-text-muted)'
          "
        >
          <CheckCircle2
            v-if="siteStore.site?.currentVersion != null"
            class="h-3 w-3 text-emerald-500"
            aria-hidden="true"
          />
          <span>
            {{
              siteStore.site?.currentVersion != null
                ? `已发布 v${siteStore.site.currentVersion}`
                : '未发布'
            }}
          </span>
        </span>
      </div>

      <!-- Center: Lovable / v0 Browser Address & Viewport Pill (Preview Mode) -->
      <div
        v-if="siteStore.activeTab === 'preview' && siteStore.activePreviewUrl"
        class="flex min-w-0 items-center gap-1.5"
      >
        <div
          class="flex min-w-0 items-center gap-1 rounded-full border px-1.5 py-0.5 wa-subtle"
          style="border-color: var(--wa-border)"
        >
          <!-- Device Viewport Group -->
          <div role="group" aria-label="预览设备尺寸" class="flex items-center gap-0.5">
            <button
              type="button"
              aria-label="桌面端视口"
              title="桌面端"
              :aria-pressed="previewViewport === 'desktop'"
              class="inline-flex min-h-6 min-w-6 items-center justify-center rounded-full p-1 transition"
              :class="previewViewport === 'desktop' ? 'wa-elevated shadow-2xs' : 'opacity-60 hover:opacity-100'"
              style="color: var(--wa-text-primary)"
              @click="previewViewport = 'desktop'"
            >
              <Monitor class="h-3 w-3" aria-hidden="true" />
            </button>
            <button
              type="button"
              aria-label="平板视口"
              title="平板 (768px)"
              :aria-pressed="previewViewport === 'tablet'"
              class="inline-flex min-h-6 min-w-6 items-center justify-center rounded-full p-1 transition"
              :class="previewViewport === 'tablet' ? 'wa-elevated shadow-2xs' : 'opacity-60 hover:opacity-100'"
              style="color: var(--wa-text-primary)"
              @click="previewViewport = 'tablet'"
            >
              <Tablet class="h-3 w-3" aria-hidden="true" />
            </button>
            <button
              type="button"
              aria-label="手机视口"
              title="手机 (390px)"
              :aria-pressed="previewViewport === 'mobile'"
              class="inline-flex min-h-6 min-w-6 items-center justify-center rounded-full p-1 transition"
              :class="previewViewport === 'mobile' ? 'wa-elevated shadow-2xs' : 'opacity-60 hover:opacity-100'"
              style="color: var(--wa-text-primary)"
              @click="previewViewport = 'mobile'"
            >
              <Smartphone class="h-3 w-3" aria-hidden="true" />
            </button>
          </div>

          <!-- Address Copy Chip (visible when canvas container >= 760px) -->
          <button
            type="button"
            :aria-label="urlCopied ? '预览链接已复制' : '复制预览链接'"
            title="点击复制预览地址"
            class="wa-cq-lg-show max-w-[180px] items-center gap-1 rounded-full px-2 py-0.5 font-mono text-[11px] transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06]"
            style="color: var(--wa-text-secondary)"
            @click="copyPreviewUrl"
          >
            <ShieldCheck class="h-3 w-3 shrink-0 text-emerald-500" aria-hidden="true" />
            <span class="truncate">{{ siteStore.activePreviewUrl }}</span>
            <Check v-if="urlCopied" class="h-3 w-3 shrink-0 text-emerald-500" aria-hidden="true" />
            <Copy v-else class="h-2.5 w-2.5 shrink-0 opacity-60" aria-hidden="true" />
          </button>

          <span
            role="separator"
            aria-orientation="vertical"
            class="h-3.5 border-l"
            style="border-color: var(--wa-border)"
          />

          <button
            type="button"
            data-testid="refresh-preview-btn"
            aria-label="刷新预览"
            title="刷新预览"
            class="inline-flex min-h-6 min-w-6 items-center justify-center rounded-full p-1 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.08]"
            style="color: var(--wa-text-secondary)"
            @click="siteStore.refreshPreview()"
          >
            <RefreshCw class="h-3 w-3" aria-hidden="true" />
          </button>
          <a
            data-testid="open-preview-link"
            :href="siteStore.activePreviewUrl"
            target="_blank"
            rel="noopener noreferrer"
            aria-label="在新标签页打开预览"
            title="新标签页打开预览"
            class="inline-flex min-h-6 min-w-6 items-center justify-center rounded-full p-1 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.08]"
            style="color: var(--wa-text-secondary)"
          >
            <ExternalLink class="h-3 w-3" aria-hidden="true" />
          </a>
        </div>
      </div>

      <!-- Right: Inspect + Compact Utility Icons + Publish Primary CTA + Fullscreen / Close -->
      <div class="flex shrink-0 items-center gap-1.5">
        <button
          v-if="siteStore.activeTab === 'preview' && siteStore.activePreviewUrl"
          type="button"
          data-testid="canvas-inspect-toggle"
          :disabled="!canInspect || inspectorUnavailable"
          :aria-pressed="selectionStore.inspectMode && canInspect"
          :title="inspectDisabledTooltip"
          class="inline-flex min-h-7 items-center gap-1 rounded-lg border px-2 py-1 text-xs font-medium transition hover:bg-black/[0.04] disabled:cursor-not-allowed disabled:opacity-45 dark:hover:bg-white/[0.06]"
          :class="selectionStore.inspectMode && canInspect ? '' : 'wa-surface'"
          :style="
            selectionStore.inspectMode && canInspect
              ? 'background-color: var(--wa-brand-soft); border-color: color-mix(in oklab, var(--wa-brand) 48%, transparent); color: var(--wa-brand-text)'
              : 'color: var(--wa-text-secondary)'
          "
          @click="selectionStore.toggleInspectMode()"
        >
          <MousePointerClick class="h-3.5 w-3.5" aria-hidden="true" />
          <span class="wa-cq-md-show">{{ selectionStore.inspectMode && canInspect ? '退出点选' : '点选' }}</span>
        </button>

        <!-- Download Vue Source ZIP -->
        <button
          v-if="siteStore.activePreviewVersion != null"
          type="button"
          data-testid="download-source-btn"
          aria-label="下载 Vue 项目源码压缩包"
          title="下载源码 (.zip)"
          :disabled="siteStore.downloadingSource"
          class="inline-flex min-h-7 min-w-7 items-center justify-center rounded-lg border p-1.5 text-xs font-medium transition hover:bg-black/[0.04] disabled:opacity-50 dark:hover:bg-white/[0.06] wa-surface"
          style="color: var(--wa-text-secondary)"
          @click="siteStore.downloadSourceZip()"
        >
          <Loader2
            v-if="siteStore.downloadingSource"
            class="h-3.5 w-3.5 animate-spin"
            aria-hidden="true"
          />
          <Download v-else class="h-3.5 w-3.5" aria-hidden="true" />
        </button>

        <!-- Live Published Site Link -->
        <a
          v-if="siteStore.resolvedPublishUrl"
          data-testid="published-link"
          :href="siteStore.resolvedPublishUrl"
          target="_blank"
          rel="noopener noreferrer"
          aria-label="访问线上站点"
          title="访问线上站点"
          class="inline-flex min-h-7 min-w-7 items-center justify-center rounded-lg border p-1.5 text-xs font-medium transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06] wa-surface"
          style="color: var(--wa-emerald-text)"
        >
          <Globe class="h-3.5 w-3.5" aria-hidden="true" />
        </a>

        <!-- Rollback Menu Trigger -->
        <div
          v-if="siteStore.publishableVersions.length > 0"
          ref="rollbackDropdownRef"
          class="relative"
        >
          <button
            id="rollback-menu-trigger"
            ref="rollbackTriggerRef"
            type="button"
            data-testid="rollback-trigger"
            aria-label="版本回滚"
            title="切换/回滚线上版本"
            aria-haspopup="menu"
            :aria-expanded="rollbackMenuOpen"
            :disabled="siteStore.rollingBack || siteStore.publishing"
            class="inline-flex min-h-7 min-w-7 items-center justify-center rounded-lg border p-1.5 text-xs font-medium transition hover:bg-black/[0.04] disabled:opacity-50 dark:hover:bg-white/[0.06] wa-surface"
            style="color: var(--wa-text-secondary)"
            @click="toggleRollbackMenu"
            @keydown.down.prevent="openRollbackMenuByKeyboard"
          >
            <Loader2
              v-if="siteStore.rollingBack"
              class="h-3.5 w-3.5 animate-spin"
              aria-hidden="true"
            />
            <RotateCcw v-else class="h-3.5 w-3.5" aria-hidden="true" />
          </button>

          <div
            v-if="rollbackMenuOpen"
            ref="rollbackMenuRef"
            data-testid="rollback-menu"
            role="menu"
            aria-labelledby="rollback-menu-trigger"
            class="absolute right-0 z-50 mt-1.5 w-52 rounded-xl border py-1.5 shadow-xl wa-elevated wa-dropdown-enter"
            @keydown="handleMenuKeydown"
          >
            <div
              class="border-b px-3 py-1.5 text-[11px] font-semibold"
              style="border-color: var(--wa-border); color: var(--wa-text-muted)"
            >
              原子切换线上版本
            </div>
            <button
              v-for="ver in siteStore.publishableVersions"
              :key="ver.version"
              type="button"
              role="menuitem"
              :data-testid="`rollback-option-v${ver.version}`"
              class="flex w-full items-center justify-between px-3 py-1.5 text-left text-xs transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06]"
              :class="
                ver.version === siteStore.site?.currentVersion
                  ? 'font-semibold text-emerald-600 dark:text-emerald-400'
                  : ''
              "
              :style="
                ver.version === siteStore.site?.currentVersion
                  ? undefined
                  : 'color: var(--wa-text-primary)'
              "
              @click="handleRollback(ver.version)"
            >
              <span class="font-mono">v{{ ver.version }}</span>
              <span class="text-[11px]" style="color: var(--wa-text-muted)">
                {{
                  ver.version === siteStore.site?.currentVersion
                    ? '当前线上'
                    : ver.status
                }}
              </span>
            </button>
          </div>
        </div>

        <!-- Primary Publish CTA -->
        <button
          type="button"
          data-testid="publish-btn"
          :disabled="
            siteStore.publishing ||
            siteStore.rollingBack ||
            siteStore.activePreviewVersion == null
          "
          class="inline-flex min-h-7 items-center gap-1 rounded-lg bg-slate-900 px-2.5 py-1 text-xs font-semibold text-white shadow-2xs transition hover:bg-slate-800 disabled:cursor-not-allowed disabled:opacity-45 dark:bg-emerald-500 dark:text-slate-950 dark:hover:bg-emerald-400"
          @click="siteStore.publishVersion()"
        >
          <Loader2
            v-if="siteStore.publishing"
            class="h-3.5 w-3.5 animate-spin"
            aria-hidden="true"
          />
          <Rocket v-else class="h-3.5 w-3.5" aria-hidden="true" />
          <span>发布 v{{ siteStore.activePreviewVersion ?? '-' }}</span>
        </button>

        <span
          role="separator"
          aria-orientation="vertical"
          class="h-4 border-l"
          style="border-color: var(--wa-border)"
        />

        <!-- Fullscreen Toggle -->
        <button
          type="button"
          data-testid="canvas-fullscreen-btn"
          :aria-pressed="isCanvasFullscreen"
          :aria-label="isCanvasFullscreen ? '退出画布全屏' : '展开画布全屏'"
          :title="isCanvasFullscreen ? '退出全屏 (Esc)' : '展开全屏'"
          class="inline-flex min-h-7 min-w-7 items-center justify-center rounded-lg p-1.5 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.08]"
          style="color: var(--wa-text-muted)"
          @click="toggleCanvasFullscreen"
        >
          <Minimize2 v-if="isCanvasFullscreen" class="h-3.5 w-3.5" aria-hidden="true" />
          <Maximize2 v-else class="h-3.5 w-3.5" aria-hidden="true" />
        </button>

        <!-- Close Canvas -->
        <button
          type="button"
          data-testid="close-canvas-btn"
          aria-label="收起画布"
          title="收起画布"
          class="inline-flex min-h-7 min-w-7 items-center justify-center rounded-lg p-1.5 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.08]"
          style="color: var(--wa-text-muted)"
          @click="handleCloseCanvas"
        >
          <X class="h-4 w-4" aria-hidden="true" />
        </button>
      </div>
    </header>

    <p role="status" class="visually-hidden">{{ statusAnnouncement }}</p>

    <!-- Active Inspect Mode Hint Bar -->
    <div
      v-if="selectionStore.inspectMode && canInspect"
      data-testid="inspect-hint-bar"
      role="status"
      class="flex flex-wrap items-center justify-between gap-2 border-b px-3.5 py-1.5 text-xs"
      style="background-color: var(--wa-brand-soft); border-color: var(--wa-border); color: var(--wa-brand-text)"
    >
      <span class="flex items-center gap-1.5">
        <MousePointerClick class="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
        <span>
          {{
            selectionStore.limitNotice ||
            '已开启元素点选：悬停并点击预览页中的任意元素（最多 5 个，按 Esc 退出）'
          }}
        </span>
      </span>
      <button
        type="button"
        class="rounded-md px-2 py-0.5 font-medium transition hover:bg-black/[0.06] dark:hover:bg-white/[0.08]"
        @click="selectionStore.setInspectMode(false)"
      >
        完成点选
      </button>
    </div>

    <!-- Action Feedback Banner -->
    <div
      v-if="siteStore.actionError"
      role="alert"
      class="flex items-center justify-between border-b border-red-500/30 bg-red-500/10 px-3.5 py-1.5 text-xs text-red-600 dark:text-red-300 wa-enter"
    >
      <span class="flex items-center gap-1.5">
        <AlertCircle class="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
        <span>{{ siteStore.actionError }}</span>
      </span>
      <button
        type="button"
        class="rounded px-1.5 py-0.5 font-medium hover:bg-red-500/15"
        @click="siteStore.actionError = null"
      >
        关闭
      </button>
    </div>

    <div
      v-else-if="siteStore.actionSuccess"
      role="status"
      aria-live="polite"
      class="flex items-center justify-between border-b border-emerald-500/30 bg-emerald-500/10 px-3.5 py-1.5 text-xs text-emerald-700 dark:text-emerald-300 wa-enter"
    >
      <span class="flex items-center gap-1.5">
        <CheckCircle2 class="h-3.5 w-3.5 shrink-0 text-emerald-500" aria-hidden="true" />
        <span>{{ siteStore.actionSuccess }}</span>
      </span>
      <button
        type="button"
        class="rounded px-1.5 py-0.5 font-medium hover:bg-emerald-500/15"
        @click="siteStore.actionSuccess = null"
      >
        关闭
      </button>
    </div>

    <!-- Body: Live Preview Stage or Syntax-Highlighted CodeViewer -->
    <div
      class="relative min-h-0 flex-1 overflow-auto"
      :class="siteStore.activeTab === 'preview' && previewViewport !== 'desktop' ? 'wa-dot-stage' : 'wa-canvas-bg'"
    >
      <template v-if="siteStore.activeTab === 'preview'">
        <div
          v-if="siteStore.activePreviewUrl"
          class="transition-all duration-200"
          :class="viewportFrameClass"
          :style="previewViewport !== 'desktop' ? 'border-color: var(--wa-border-strong)' : undefined"
        >
          <!-- Device Simulator Header Bar (Tablet / Mobile) -->
          <div
            v-if="previewViewport !== 'desktop'"
            class="flex h-7 shrink-0 items-center justify-between border-b px-3 text-[10.5px] font-medium wa-subtle"
            style="border-color: var(--wa-border); color: var(--wa-text-muted)"
          >
            <div class="flex items-center gap-1.5" aria-hidden="true">
              <span class="h-2 w-2 rounded-full bg-slate-400/50" />
              <span class="h-2 w-2 rounded-full bg-slate-400/50" />
              <span class="h-2 w-2 rounded-full bg-slate-400/50" />
            </div>
            <span class="font-mono">{{ viewportDimensionLabel }}</span>
            <span class="w-8" aria-hidden="true" />
          </div>

          <iframe
            :key="`${siteStore.activePreviewUrl}::${siteStore.previewRefreshNonce}`"
            ref="previewIframeRef"
            data-testid="preview-iframe"
            :src="siteStore.activePreviewUrl"
            sandbox="allow-scripts allow-same-origin allow-forms allow-downloads"
            referrerpolicy="no-referrer"
            class="min-h-0 flex-1 h-full w-full border-0 bg-white"
            title="Web App Preview"
            @load="handleIframeLoad"
          />
        </div>
        <div
          v-else
          class="flex h-full items-center justify-center text-xs"
          style="color: var(--wa-text-muted)"
        >
          暂无可预览版本，请先构建应用
        </div>
      </template>

      <CodeViewer v-else />
    </div>
  </div>
</template>
