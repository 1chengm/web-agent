<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue';
import {
  AlertCircle,
  ChevronLeft,
  ChevronRight,
  Layers,
  Loader2,
  Presentation,
  RotateCcw,
  ZoomIn,
  ZoomOut,
} from 'lucide-vue-next';

type PptxViewMode = 'list' | 'slide';

interface PptxPreviewerHandle {
  slideCount: number;
  currentIndex: number;
  preview(file: ArrayBuffer): Promise<unknown>;
  renderNextSlide(): void;
  renderPreSlide(): void;
  renderSingleSlide(index: number): void;
  destroy(): void;
}

const props = defineProps<{
  blob: Blob;
  filename: string;
}>();

const stageScrollRef = ref<HTMLElement | null>(null);
const mountHostRef = ref<HTMLElement | null>(null);
const rendering = ref(true);
const renderError = ref<string | null>(null);
const viewMode = ref<PptxViewMode>('list');
const zoom = ref(100);
const slideCount = ref(0);
const currentSlide = ref(1);
const statusAnnouncement = ref('');

let previewer: PptxPreviewerHandle | null = null;
let renderNonce = 0;

function disposePreviewer(): void {
  if (previewer) {
    try {
      previewer.destroy();
    } catch {
      // Ignore dispose errors
    }
    previewer = null;
  }
  mountHostRef.value?.replaceChildren();
}

function computeSlideDimensions(): { width: number; height: number } {
  const containerWidth = stageScrollRef.value?.clientWidth ?? 820;
  const usableWidth = Math.max(480, Math.min(960, Math.floor(containerWidth - 56)));
  const height = Math.round((usableWidth * 9) / 16);
  return { width: usableWidth, height };
}

async function renderPptx(): Promise<void> {
  const host = mountHostRef.value;
  if (!host) return;

  const nonce = ++renderNonce;
  rendering.value = true;
  renderError.value = null;
  slideCount.value = 0;
  currentSlide.value = 1;
  disposePreviewer();

  try {
    const [{ init }, arrayBuffer] = await Promise.all([
      import('pptx-preview'),
      props.blob.arrayBuffer(),
    ]);
    if (nonce !== renderNonce) return;

    const { width, height } = computeSlideDimensions();
    const instance = init(host, {
      width,
      height,
      mode: viewMode.value,
    }) as unknown as PptxPreviewerHandle;
    previewer = instance;

    await instance.preview(arrayBuffer);
    if (nonce !== renderNonce) {
      disposePreviewer();
      return;
    }

    slideCount.value = Number(instance.slideCount) || 0;
    currentSlide.value = slideCount.value > 0 ? 1 : 0;
  } catch (err) {
    if (nonce !== renderNonce) return;
    renderError.value = err instanceof Error ? err.message : 'PPTX 幻灯片解析失败，请直接下载查看';
  } finally {
    if (nonce === renderNonce) {
      rendering.value = false;
    }
  }
}

function switchViewMode(mode: PptxViewMode): void {
  if (viewMode.value === mode) return;
  viewMode.value = mode;
  statusAnnouncement.value = mode === 'slide' ? '已切换为分页放映模式' : '已切换为连续浏览模式';
  void renderPptx();
}

function goPrevSlide(): void {
  if (!previewer || viewMode.value !== 'slide' || currentSlide.value <= 1) return;
  previewer.renderPreSlide();
  currentSlide.value = Math.max(1, currentSlide.value - 1);
  statusAnnouncement.value = `第 ${currentSlide.value} 页，共 ${slideCount.value} 页`;
}

function goNextSlide(): void {
  if (!previewer || viewMode.value !== 'slide' || currentSlide.value >= slideCount.value) return;
  previewer.renderNextSlide();
  currentSlide.value = Math.min(slideCount.value, currentSlide.value + 1);
  statusAnnouncement.value = `第 ${currentSlide.value} 页，共 ${slideCount.value} 页`;
}

function setZoom(next: number): void {
  zoom.value = Math.min(150, Math.max(60, next));
  statusAnnouncement.value = `幻灯片缩放 ${zoom.value}%`;
}

function handleKeydown(event: KeyboardEvent): void {
  if (viewMode.value !== 'slide') return;
  if (event.key === 'ArrowLeft' || event.key === 'ArrowUp') {
    event.preventDefault();
    goPrevSlide();
  } else if (event.key === 'ArrowRight' || event.key === 'ArrowDown') {
    event.preventDefault();
    goNextSlide();
  }
}

onMounted(() => {
  void renderPptx();
});

watch(
  () => props.blob,
  () => {
    void renderPptx();
  },
);

onBeforeUnmount(() => {
  renderNonce += 1;
  disposePreviewer();
});
</script>

<template>
  <div
    data-testid="pptx-preview"
    tabindex="0"
    class="flex min-h-0 flex-1 flex-col overflow-hidden outline-none"
    @keydown="handleKeydown"
  >
    <!-- Compact Slide Viewer Sub-toolbar -->
    <div
      role="toolbar"
      aria-label="PPTX 幻灯片控制"
      class="flex shrink-0 flex-wrap items-center justify-between gap-2 border-b px-3.5 py-1.5 wa-surface"
      style="border-color: var(--wa-border)"
    >
      <div class="flex items-center gap-2">
        <div
          role="group"
          aria-label="阅读模式"
          class="inline-flex items-center gap-0.5 rounded-lg border p-0.5 wa-subtle"
          style="border-color: var(--wa-border)"
        >
          <button
            type="button"
            data-testid="pptx-mode-list"
            :aria-pressed="viewMode === 'list'"
            class="inline-flex min-h-6 items-center gap-1 rounded-md px-2 py-0.5 text-[11px] font-medium transition"
            :class="viewMode === 'list' ? 'wa-elevated shadow-2xs' : 'opacity-70 hover:opacity-100'"
            :style="viewMode === 'list' ? 'color: var(--wa-text-primary)' : 'color: var(--wa-text-secondary)'"
            @click="switchViewMode('list')"
          >
            <Layers class="h-3 w-3" aria-hidden="true" />
            <span>连续浏览</span>
          </button>
          <button
            type="button"
            data-testid="pptx-mode-slide"
            :aria-pressed="viewMode === 'slide'"
            class="inline-flex min-h-6 items-center gap-1 rounded-md px-2 py-0.5 text-[11px] font-medium transition"
            :class="viewMode === 'slide' ? 'wa-elevated shadow-2xs' : 'opacity-70 hover:opacity-100'"
            :style="viewMode === 'slide' ? 'color: var(--wa-text-primary)' : 'color: var(--wa-text-secondary)'"
            @click="switchViewMode('slide')"
          >
            <Presentation class="h-3 w-3" aria-hidden="true" />
            <span>分页放映</span>
          </button>
        </div>

        <span
          v-if="slideCount > 0 && viewMode === 'list'"
          class="rounded-md px-1.5 py-0.5 font-mono text-[11px] wa-subtle"
          style="color: var(--wa-text-muted)"
        >
          共 {{ slideCount }} 页
        </span>
      </div>

      <div class="flex items-center gap-2">
        <!-- Slide Pager in Single-Slide Mode -->
        <div
          v-if="viewMode === 'slide' && slideCount > 0"
          role="group"
          aria-label="幻灯片翻页"
          class="flex items-center gap-1"
        >
          <button
            type="button"
            aria-label="上一页"
            title="上一页 (←)"
            :disabled="currentSlide <= 1"
            class="inline-flex min-h-6 min-w-6 items-center justify-center rounded-md border p-1 transition hover:bg-black/[0.04] disabled:opacity-35 dark:hover:bg-white/[0.08] wa-surface"
            style="color: var(--wa-text-primary)"
            @click="goPrevSlide"
          >
            <ChevronLeft class="h-3.5 w-3.5" aria-hidden="true" />
          </button>
          <span
            class="min-w-[52px] text-center font-mono text-[11px] font-medium tabular-nums"
            style="color: var(--wa-text-primary)"
          >
            {{ currentSlide }} / {{ slideCount }}
          </span>
          <button
            type="button"
            aria-label="下一页"
            title="下一页 (→)"
            :disabled="currentSlide >= slideCount"
            class="inline-flex min-h-6 min-w-6 items-center justify-center rounded-md border p-1 transition hover:bg-black/[0.04] disabled:opacity-35 dark:hover:bg-white/[0.08] wa-surface"
            style="color: var(--wa-text-primary)"
            @click="goNextSlide"
          >
            <ChevronRight class="h-3.5 w-3.5" aria-hidden="true" />
          </button>
        </div>

        <div role="group" aria-label="缩放比例" class="flex items-center gap-1">
          <button
            type="button"
            aria-label="缩小幻灯片"
            title="缩小"
            :disabled="zoom <= 60"
            class="inline-flex min-h-6 min-w-6 items-center justify-center rounded-md p-1 transition hover:bg-black/[0.05] disabled:opacity-40 dark:hover:bg-white/[0.08]"
            style="color: var(--wa-text-secondary)"
            @click="setZoom(zoom - 10)"
          >
            <ZoomOut class="h-3.5 w-3.5" aria-hidden="true" />
          </button>
          <span
            class="min-w-[42px] text-center font-mono text-[11px] font-medium tabular-nums"
            style="color: var(--wa-text-primary)"
          >
            {{ zoom }}%
          </span>
          <button
            type="button"
            aria-label="放大幻灯片"
            title="放大"
            :disabled="zoom >= 150"
            class="inline-flex min-h-6 min-w-6 items-center justify-center rounded-md p-1 transition hover:bg-black/[0.05] disabled:opacity-40 dark:hover:bg-white/[0.08]"
            style="color: var(--wa-text-secondary)"
            @click="setZoom(zoom + 10)"
          >
            <ZoomIn class="h-3.5 w-3.5" aria-hidden="true" />
          </button>
          <button
            v-if="zoom !== 100"
            type="button"
            aria-label="重置缩放"
            title="重置 100%"
            class="inline-flex min-h-6 min-w-6 items-center justify-center rounded-md p-1 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.08]"
            style="color: var(--wa-text-muted)"
            @click="setZoom(100)"
          >
            <RotateCcw class="h-3 w-3" aria-hidden="true" />
          </button>
        </div>
      </div>
    </div>

    <p role="status" class="visually-hidden">{{ statusAnnouncement }}</p>

    <!-- Slide Stage -->
    <div ref="stageScrollRef" class="relative min-h-0 flex-1 overflow-auto wa-reading-stage">
      <div
        v-if="rendering"
        class="absolute inset-0 z-10 flex flex-col items-center justify-center gap-2 text-xs wa-reading-stage"
        style="color: var(--wa-text-muted)"
      >
        <Loader2 class="h-5 w-5 animate-spin" style="color: var(--wa-brand)" aria-hidden="true" />
        <span>正在解析演示文稿 {{ filename }}…</span>
      </div>

      <div
        v-else-if="renderError"
        role="alert"
        class="flex h-full flex-col items-center justify-center gap-2.5 p-6 text-center"
      >
        <AlertCircle class="h-6 w-6 text-red-500" aria-hidden="true" />
        <p class="max-w-md text-xs text-red-600 dark:text-red-400">{{ renderError }}</p>
      </div>

      <div
        v-show="!renderError"
        class="mx-auto flex w-fit flex-col items-center px-5 py-6"
        :style="{ zoom: `${zoom}%` }"
      >
        <div ref="mountHostRef" class="wa-pptx-host" />
      </div>
    </div>
  </div>
</template>

<style scoped>
.wa-pptx-host :deep(.pptx-preview-wrapper) {
  background: transparent !important;
  overflow: visible !important;
  height: auto !important;
}

.wa-pptx-host :deep(.pptx-preview-slide-wrapper) {
  color-scheme: light;
  background-color: #ffffff;
  color: #111827;
  border-radius: 12px;
  overflow: hidden;
  border: 1px solid rgba(15, 23, 42, 0.1);
  box-shadow:
    0 12px 30px -10px rgba(15, 23, 42, 0.18),
    0 2px 8px rgba(15, 23, 42, 0.06);
  margin-bottom: 18px;
}
</style>
