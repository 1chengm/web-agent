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
  Loader2,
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

const previewIframeRef = ref<HTMLIFrameElement | null>(null);
const inspectorUnavailable = ref(false);
let inspectorController: PreviewInspectorController | null = null;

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
    return '当前预览页暂不支持同源元素检查';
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

const viewportFrameClass = computed(() => {
  switch (previewViewport.value) {
    case 'tablet':
      return 'mx-auto my-3 h-[calc(100%-1.5rem)] w-full max-w-[768px] overflow-hidden rounded-2xl border shadow-xl';
    case 'mobile':
      return 'mx-auto my-3 h-[calc(100%-1.5rem)] w-full max-w-[390px] overflow-hidden rounded-3xl border shadow-xl';
    default:
      return 'h-full w-full';
  }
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
    setTimeout(() => {
      urlCopied.value = false;
    }, 1500);
  } catch {
    // Ignore clipboard errors in non-secure test contexts
  }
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
    <!-- Top Header: Site Info & Publish / Rollback Actions (z-20 keeps dropdowns above sub-toolbar & iframe while staying below mobile sidebar z-50) -->
    <header
      class="relative z-20 flex flex-wrap items-center justify-between gap-2 border-b px-3 py-2 sm:px-4 sm:py-2.5 wa-glass-header"
    >
      <div class="flex min-w-0 items-center gap-2.5">
        <h2 class="truncate text-sm font-semibold" style="color: var(--wa-text-primary)">
          {{ siteStore.site?.title || 'Web 应用预览' }}
        </h2>

        <div
          v-if="availableVersionNumbers.length > 0"
          ref="versionDropdownRef"
          class="relative"
        >
          <button
            id="canvas-version-trigger"
            ref="versionTriggerRef"
            type="button"
            data-testid="version-selector"
            aria-label="选择预览版本"
            aria-haspopup="listbox"
            :aria-expanded="versionMenuOpen"
            class="inline-flex min-h-7.5 items-center gap-1.5 rounded-lg border px-2.5 py-1 font-mono text-xs font-semibold transition hover:shadow-2xs wa-surface"
            style="color: var(--wa-text-primary)"
            @click="toggleVersionMenu"
            @keydown.down.prevent="openVersionMenuByKeyboard"
          >
            <span>v{{ siteStore.activePreviewVersion ?? availableVersionNumbers[0] }}</span>
            <ChevronDown
              class="h-3.5 w-3.5 opacity-60 transition-transform duration-150"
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
            class="absolute left-0 z-50 mt-1.5 w-44 rounded-2xl border py-1.5 shadow-xl wa-elevated wa-dropdown-enter-left"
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
              class="flex w-full items-center justify-between gap-2 px-3 py-2 text-left text-xs transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06]"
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

        <span
          data-testid="published-badge"
          class="inline-flex items-center gap-1 rounded-full px-2.5 py-0.5 text-xs font-medium"
          :class="
            siteStore.site?.currentVersion != null
              ? 'border border-emerald-500/30 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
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

      <!-- Top-Right Action Controls -->
      <div class="flex flex-wrap items-center gap-2">
        <!-- Visual Element Selection Toggle (Latest Version Only, alongside 下载源码 / 访问线上) -->
        <button
          v-if="siteStore.activeTab === 'preview' && siteStore.activePreviewUrl"
          type="button"
          data-testid="canvas-inspect-toggle"
          :disabled="!canInspect || inspectorUnavailable"
          :aria-pressed="selectionStore.inspectMode && canInspect"
          :title="inspectDisabledTooltip"
          class="inline-flex min-h-8 items-center gap-1 rounded-lg border px-2.5 py-1.5 text-xs font-medium transition hover:shadow-2xs disabled:cursor-not-allowed disabled:opacity-45"
          :class="selectionStore.inspectMode && canInspect ? '' : 'wa-surface'"
          :style="
            selectionStore.inspectMode && canInspect
              ? 'background-color: var(--wa-brand-soft); border-color: color-mix(in oklab, var(--wa-brand) 48%, transparent); color: var(--wa-brand-text)'
              : 'color: var(--wa-text-primary)'
          "
          @click="selectionStore.toggleInspectMode()"
        >
          <MousePointerClick class="h-3.5 w-3.5" aria-hidden="true" />
          <span>{{ selectionStore.inspectMode && canInspect ? '退出点选' : '选择元素' }}</span>
        </button>

        <!-- Download Vue Project Source ZIP (left of 访问线上) -->
        <button
          v-if="siteStore.activePreviewVersion != null"
          type="button"
          data-testid="download-source-btn"
          aria-label="下载 Vue 项目源码压缩包"
          title="下载当前版本 Vue 项目源码 (.zip)"
          :disabled="siteStore.downloadingSource"
          class="inline-flex min-h-8 items-center gap-1 rounded-lg border px-2.5 py-1.5 text-xs font-medium transition hover:shadow-2xs disabled:opacity-50 wa-surface"
          style="color: var(--wa-text-primary)"
          @click="siteStore.downloadSourceZip()"
        >
          <Loader2
            v-if="siteStore.downloadingSource"
            class="h-3.5 w-3.5 animate-spin"
            aria-hidden="true"
          />
          <Download v-else class="h-3.5 w-3.5" style="color: var(--wa-brand)" aria-hidden="true" />
          <span>下载源码</span>
        </button>

        <a
          v-if="siteStore.resolvedPublishUrl"
          data-testid="published-link"
          :href="siteStore.resolvedPublishUrl"
          target="_blank"
          rel="noopener noreferrer"
          class="inline-flex min-h-8 items-center gap-1 rounded-lg border px-2.5 py-1.5 text-xs font-medium transition hover:shadow-2xs wa-surface"
          style="color: var(--wa-text-primary)"
        >
          <ExternalLink class="h-3.5 w-3.5 text-sky-500" aria-hidden="true" />
          <span>访问线上</span>
        </a>

        <!-- Rollback Dropdown Menu -->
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
            aria-haspopup="menu"
            :aria-expanded="rollbackMenuOpen"
            :disabled="siteStore.rollingBack || siteStore.publishing"
            class="inline-flex min-h-8 items-center gap-1 rounded-lg border px-2.5 py-1.5 text-xs font-medium transition hover:shadow-2xs disabled:opacity-50 wa-surface"
            style="color: var(--wa-text-primary)"
            @click="toggleRollbackMenu"
            @keydown.down.prevent="openRollbackMenuByKeyboard"
          >
            <Loader2
              v-if="siteStore.rollingBack"
              class="h-3.5 w-3.5 animate-spin"
              aria-hidden="true"
            />
            <RotateCcw v-else class="h-3.5 w-3.5" aria-hidden="true" />
            <span>回滚</span>
            <ChevronDown class="h-3 w-3 opacity-70" aria-hidden="true" />
          </button>

          <div
            v-if="rollbackMenuOpen"
            ref="rollbackMenuRef"
            data-testid="rollback-menu"
            role="menu"
            aria-labelledby="rollback-menu-trigger"
            class="absolute right-0 z-50 mt-1.5 w-52 rounded-2xl border py-1.5 shadow-xl wa-elevated wa-dropdown-enter"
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
              class="flex w-full items-center justify-between px-3 py-2 text-left text-xs transition hover:bg-indigo-500/10"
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

        <!-- Publish Button -->
        <button
          type="button"
          data-testid="publish-btn"
          :disabled="
            siteStore.publishing ||
            siteStore.rollingBack ||
            siteStore.activePreviewVersion == null
          "
          class="inline-flex min-h-8 items-center gap-1.5 rounded-lg bg-gradient-to-r from-emerald-600 to-teal-600 px-3 py-1.5 text-xs font-semibold text-white shadow-xs transition hover:opacity-95 disabled:cursor-not-allowed disabled:opacity-50"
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

        <button
          type="button"
          data-testid="close-canvas-btn"
          aria-label="收起画布"
          class="inline-flex min-h-8 min-w-8 items-center justify-center rounded-lg p-1.5 transition hover:opacity-80"
          style="color: var(--wa-text-muted)"
          @click="siteStore.toggleCanvas(false)"
        >
          <X class="h-4 w-4" aria-hidden="true" />
        </button>
      </div>
    </header>

    <!-- Sub-Toolbar: Preview / Code Tabs, Viewport Switcher & URL Controls -->
    <div
      class="flex flex-wrap items-center justify-between gap-2 border-b px-4 py-1.5 wa-subtle"
    >
      <div class="flex items-center gap-2.5">
        <div
          role="tablist"
          aria-label="画布视图切换"
          class="flex items-center gap-1 rounded-xl border p-0.5 wa-surface"
          @keydown="handleTablistKeydown"
        >
          <button
            type="button"
            role="tab"
            :aria-selected="siteStore.activeTab === 'preview'"
            data-testid="tab-preview"
            class="inline-flex min-h-7 items-center gap-1.5 rounded-lg px-3 py-1 text-xs font-semibold transition"
            :class="
              siteStore.activeTab === 'preview'
                ? 'shadow-2xs'
                : 'opacity-75 hover:opacity-100'
            "
            :style="
              siteStore.activeTab === 'preview'
                ? 'background-color: var(--wa-brand); color: var(--wa-brand-fg)'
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
            class="inline-flex min-h-7 items-center gap-1.5 rounded-lg px-3 py-1 text-xs font-semibold transition"
            :class="
              siteStore.activeTab === 'code'
                ? 'shadow-2xs'
                : 'opacity-75 hover:opacity-100'
            "
            :style="
              siteStore.activeTab === 'code'
                ? 'background-color: var(--wa-brand); color: var(--wa-brand-fg)'
                : 'color: var(--wa-text-secondary)'
            "
            @click="siteStore.setActiveTab('code')"
          >
            <Code2 class="h-3.5 w-3.5" aria-hidden="true" />
            <span>代码</span>
          </button>
        </div>

        <!-- Responsive Viewport Switcher (Desktop / Tablet / Mobile) -->
        <div
          v-if="siteStore.activeTab === 'preview' && siteStore.activePreviewUrl"
          role="group"
          aria-label="预览设备尺寸"
          class="hidden items-center gap-0.5 rounded-xl border p-0.5 md:flex wa-surface"
        >
          <button
            type="button"
            aria-label="桌面端视口"
            :aria-pressed="previewViewport === 'desktop'"
            class="rounded-lg p-1.5 transition"
            :class="previewViewport === 'desktop' ? 'wa-subtle' : 'opacity-65 hover:opacity-100'"
            style="color: var(--wa-text-primary)"
            @click="previewViewport = 'desktop'"
          >
            <Monitor class="h-3.5 w-3.5" aria-hidden="true" />
          </button>
          <button
            type="button"
            aria-label="平板视口"
            :aria-pressed="previewViewport === 'tablet'"
            class="rounded-lg p-1.5 transition"
            :class="previewViewport === 'tablet' ? 'wa-subtle' : 'opacity-65 hover:opacity-100'"
            style="color: var(--wa-text-primary)"
            @click="previewViewport = 'tablet'"
          >
            <Tablet class="h-3.5 w-3.5" aria-hidden="true" />
          </button>
          <button
            type="button"
            aria-label="手机视口"
            :aria-pressed="previewViewport === 'mobile'"
            class="rounded-lg p-1.5 transition"
            :class="previewViewport === 'mobile' ? 'wa-subtle' : 'opacity-65 hover:opacity-100'"
            style="color: var(--wa-text-primary)"
            @click="previewViewport = 'mobile'"
          >
            <Smartphone class="h-3.5 w-3.5" aria-hidden="true" />
          </button>
        </div>
      </div>

      <!-- URL Address Bar & Refresh / Open Actions -->
      <div
        v-if="siteStore.activeTab === 'preview' && siteStore.activePreviewUrl"
        class="flex items-center gap-1.5"
      >
        <div
          class="hidden max-w-xs items-center gap-1.5 rounded-lg border px-2.5 py-1 xl:flex wa-surface"
        >
          <ShieldCheck class="h-3.5 w-3.5 shrink-0 text-emerald-500" aria-hidden="true" />
          <span class="truncate font-mono text-[11px]" style="color: var(--wa-text-secondary)">
            {{ siteStore.activePreviewUrl }}
          </span>
          <button
            type="button"
            :aria-label="urlCopied ? '预览链接已复制' : '复制预览链接'"
            class="ml-0.5 rounded p-0.5 transition hover:opacity-80"
            style="color: var(--wa-text-muted)"
            @click="copyPreviewUrl"
          >
            <Check v-if="urlCopied" class="h-3 w-3 text-emerald-500" aria-hidden="true" />
            <Copy v-else class="h-3 w-3" aria-hidden="true" />
          </button>
        </div>

        <button
          type="button"
          data-testid="refresh-preview-btn"
          aria-label="刷新预览"
          class="inline-flex min-h-7 min-w-7 items-center justify-center rounded-lg border p-1.5 transition hover:shadow-2xs wa-surface"
          style="color: var(--wa-text-secondary)"
          @click="siteStore.refreshPreview()"
        >
          <RefreshCw class="h-3.5 w-3.5" aria-hidden="true" />
        </button>
        <a
          data-testid="open-preview-link"
          :href="siteStore.activePreviewUrl"
          target="_blank"
          rel="noopener noreferrer"
          aria-label="在新标签页打开预览"
          class="inline-flex min-h-7 min-w-7 items-center justify-center rounded-lg border p-1.5 transition hover:shadow-2xs wa-surface"
          style="color: var(--wa-text-secondary)"
        >
          <ExternalLink class="h-3.5 w-3.5" aria-hidden="true" />
        </a>
      </div>
    </div>

    <!-- Active Inspect Mode Hint Bar -->
    <div
      v-if="selectionStore.inspectMode && canInspect"
      data-testid="inspect-hint-bar"
      role="status"
      class="flex flex-wrap items-center justify-between gap-2 border-b px-4 py-1.5 text-xs"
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

    <!-- Action Feedback Toast -->
    <div
      v-if="siteStore.actionError"
      role="alert"
      class="flex items-center justify-between border-b border-red-500/30 bg-red-500/10 px-4 py-2 text-xs text-red-600 dark:text-red-300 wa-enter"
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
      class="flex items-center justify-between border-b border-emerald-500/30 bg-emerald-500/10 px-4 py-2 text-xs text-emerald-700 dark:text-emerald-300 wa-enter"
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

    <!-- Body: Preview Iframe (on Furrow 8px drafting mat) or CodeViewer -->
    <div
      class="relative min-h-0 flex-1 overflow-auto"
      :class="siteStore.activeTab === 'preview' ? 'wa-drafting-mat' : 'wa-canvas-bg'"
    >
      <template v-if="siteStore.activeTab === 'preview'">
        <div
          v-if="siteStore.activePreviewUrl"
          class="transition-opacity duration-200"
          :class="viewportFrameClass"
          :style="previewViewport !== 'desktop' ? 'border-color: var(--wa-border-strong)' : undefined"
        >
          <iframe
            :key="`${siteStore.activePreviewUrl}::${siteStore.previewRefreshNonce}`"
            ref="previewIframeRef"
            data-testid="preview-iframe"
            :src="siteStore.activePreviewUrl"
            class="h-full w-full border-0 bg-white"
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
