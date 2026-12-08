<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import {
  AlertCircle,
  Check,
  CheckCircle2,
  ChevronDown,
  Download,
  Loader2,
  MousePointerClick,
  Palette,
  Play,
  Presentation,
  X,
} from 'lucide-vue-next';
import { useConversationStore } from '@/stores/conversation';
import { usePptStore } from '@/stores/ppt';
import { useSelectionStore } from '@/stores/selection';
import { useTurnStore } from '@/stores/turn';
import type { PptSlideStatus } from '@/types/ppt';
import PptOutlineEditor from './PptOutlineEditor.vue';
import PptSlideRenderer from './PptSlideRenderer.vue';

const conversationStore = useConversationStore();
const pptStore = usePptStore();
const selectionStore = useSelectionStore();
const turnStore = useTurnStore();

const themeMenuOpen = ref(false);

onMounted(() => {
  void pptStore.ensureThemesLoaded();
});

const isOutlineMode = computed(() => {
  const deck = pptStore.deck;
  if (!deck) return false;
  return deck.status === 'OUTLINE_DRAFT' || (deck.slides.length === 0 && deck.outline !== null);
});

const canInspectPpt = computed(
  () =>
    !isOutlineMode.value &&
    pptStore.deck !== null &&
    pptStore.activeSlide !== null &&
    pptStore.deck.status !== 'RUNNING',
);

watch(canInspectPpt, (allowed) => {
  if (!allowed && selectionStore.inspectMode) {
    selectionStore.setInspectMode(false);
  }
});

const selectedBlockMapForActiveSlide = computed<Record<string, number>>(() => {
  const deckId = pptStore.deck?.id;
  const pageIndex = pptStore.activeSlide?.pageIndex;
  if (deckId == null || pageIndex == null) return {};

  const map: Record<string, number> = {};
  selectionStore.targets.forEach((item, idx) => {
    if (
      item.kind === 'ppt_block' &&
      item.deckId === deckId &&
      item.pageIndex === pageIndex
    ) {
      map[item.blockId] = idx + 1;
    }
  });
  return map;
});

function handleSelectPptBlock(payload: {
  pageIndex: number;
  blockId: string;
  blockType: string;
  textSnippet: string;
}): void {
  if (!pptStore.deck) return;
  selectionStore.toggleTarget({
    kind: 'ppt_block',
    deckId: pptStore.deck.id,
    pageIndex: payload.pageIndex,
    blockId: payload.blockId,
    blockType: payload.blockType,
    textSnippet: payload.textSnippet,
  });
}

const stageBadge = computed(() => {
  const deck = pptStore.deck;
  if (!deck) return { label: '准备中', tone: 'neutral' };
  if (deck.status === 'OUTLINE_DRAFT') return { label: '大纲待确认', tone: 'amber' };
  if (deck.status === 'RUNNING') {
    const progress =
      pptStore.totalPages > 0 ? ` (${pptStore.readyPages}/${pptStore.totalPages})` : '';
    return { label: `生成中${progress}`, tone: 'brand' };
  }
  if (deck.status === 'PAUSED') return { label: '已暂停 · 可继续', tone: 'amber' };
  if (deck.status === 'FAILED') return { label: '生成失败', tone: 'red' };
  return { label: `已就绪 · ${deck.slides.length} 页`, tone: 'emerald' };
});

function slideStatusLabel(status: PptSlideStatus): string {
  switch (status) {
    case 'READY':
      return '就绪';
    case 'FALLBACK':
      return '精简版';
    case 'FAILED':
      return '失败';
    default:
      return '生成中';
  }
}

function slideStatusClass(status: PptSlideStatus): string {
  switch (status) {
    case 'READY':
      return 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300';
    case 'FALLBACK':
      return 'bg-amber-500/15 text-amber-700 dark:text-amber-300';
    case 'FAILED':
      return 'bg-red-500/15 text-red-600 dark:text-red-300';
    default:
      return 'bg-slate-500/15 text-slate-600 dark:text-slate-300';
  }
}

async function handleSelectTheme(themeId: string): Promise<void> {
  themeMenuOpen.value = false;
  await pptStore.changeTheme(themeId);
}

async function submitAssistantAction(prompt: string): Promise<void> {
  const convId =
    conversationStore.activeConversationId ?? pptStore.deck?.conversationId ?? null;
  if (convId == null || turnStore.isRunning) return;
  await turnStore.submitTurn(convId, prompt);
}

async function handleResumePaused(): Promise<void> {
  await submitAssistantAction('请从上次暂停处继续生成剩余未完成的 PPT 页面并导出最终文件。');
}
</script>

<template>
  <div
    data-testid="ppt-canvas"
    class="flex h-full min-w-0 flex-1 flex-col wa-surface"
  >
    <!-- Top Header Toolbar (z-20 keeps theme dropdown above slides while staying below mobile sidebar z-50) -->
    <header
      class="relative z-20 flex flex-wrap items-center justify-between gap-2 border-b px-3 py-2 sm:px-4 sm:py-2.5 wa-glass-header"
    >
      <div class="flex min-w-0 items-center gap-2.5">
        <Presentation class="h-4 w-4 shrink-0 text-amber-600 dark:text-amber-400" aria-hidden="true" />
        <h2 class="truncate text-sm font-semibold" style="color: var(--wa-text-primary)">
          {{ pptStore.deck?.title || 'PPT 演示文稿工作台' }}
        </h2>

        <span
          data-testid="ppt-stage-pill"
          class="inline-flex shrink-0 items-center gap-1 rounded-full px-2.5 py-0.5 text-[11px] font-medium"
          :class="{
            'bg-emerald-500/12 text-emerald-700 dark:text-emerald-300': stageBadge.tone === 'emerald',
            'bg-amber-500/12 text-amber-700 dark:text-amber-300': stageBadge.tone === 'amber',
            'bg-red-500/12 text-red-600 dark:text-red-300': stageBadge.tone === 'red',
            'bg-blue-500/12 text-blue-700 dark:text-blue-300': stageBadge.tone === 'brand',
            'wa-subtle': stageBadge.tone === 'neutral',
          }"
        >
          <Loader2
            v-if="pptStore.deck?.status === 'RUNNING'"
            class="h-3 w-3 animate-spin"
            aria-hidden="true"
          />
          <span>{{ stageBadge.label }}</span>
        </span>
      </div>

      <!-- Right Action Controls -->
      <div class="flex flex-wrap items-center gap-2">
        <!-- Select Block Toggle -->
        <button
          v-if="!isOutlineMode && pptStore.deck && pptStore.deck.slides.length > 0"
          type="button"
          data-testid="ppt-inspect-toggle"
          :disabled="!canInspectPpt"
          :aria-pressed="selectionStore.inspectMode && canInspectPpt"
          title="开启后点击幻灯片中的任意内容块以精准修改"
          class="inline-flex min-h-8 items-center gap-1.5 rounded-lg border px-2.5 py-1.5 text-xs font-medium transition hover:shadow-2xs disabled:cursor-not-allowed disabled:opacity-50"
          :class="selectionStore.inspectMode && canInspectPpt ? '' : 'wa-surface'"
          :style="
            selectionStore.inspectMode && canInspectPpt
              ? 'background-color: var(--wa-brand-soft); border-color: color-mix(in oklab, var(--wa-brand) 48%, transparent); color: var(--wa-brand-text)'
              : 'color: var(--wa-text-primary)'
          "
          @click="selectionStore.toggleInspectMode()"
        >
          <MousePointerClick class="h-3.5 w-3.5" aria-hidden="true" />
          <span>{{ selectionStore.inspectMode && canInspectPpt ? '退出点选' : '选择区块' }}</span>
        </button>

        <!-- Theme Switcher Dropdown -->
        <div v-if="pptStore.deck && pptStore.themes.length > 0" class="relative">
          <button
            type="button"
            data-testid="ppt-theme-trigger"
            :disabled="pptStore.switchingTheme || pptStore.deck.status === 'RUNNING'"
            class="inline-flex min-h-8 items-center gap-1.5 rounded-lg border px-2.5 py-1 text-xs font-medium transition hover:shadow-2xs disabled:opacity-50 wa-surface"
            style="color: var(--wa-text-primary)"
            @click="themeMenuOpen = !themeMenuOpen"
          >
            <Loader2 v-if="pptStore.switchingTheme" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
            <Palette v-else class="h-3.5 w-3.5 text-teal-600 dark:text-teal-400" aria-hidden="true" />
            <span>{{ pptStore.activeTheme.name }}</span>
            <ChevronDown class="h-3 w-3 opacity-65" aria-hidden="true" />
          </button>

          <div
            v-if="themeMenuOpen"
            data-testid="ppt-theme-menu"
            class="absolute right-0 z-50 mt-1.5 w-52 rounded-2xl border py-1.5 shadow-xl wa-elevated wa-dropdown-enter"
          >
            <div
              class="border-b px-3 py-1.5 text-[11px] font-semibold"
              style="border-color: var(--wa-border); color: var(--wa-text-muted)"
            >
              切换演示文稿主题
            </div>
            <button
              v-for="theme in pptStore.themes"
              :key="theme.id"
              type="button"
              :data-testid="`ppt-theme-option-${theme.id}`"
              class="flex w-full items-center justify-between gap-2 px-3 py-2 text-left text-xs transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06]"
              style="color: var(--wa-text-primary)"
              @click="handleSelectTheme(theme.id)"
            >
              <span class="flex items-center gap-2">
                <span
                  class="inline-flex h-4 w-4 items-center justify-center rounded-full border"
                  :style="{ backgroundColor: theme.bgColor, borderColor: theme.borderColor }"
                >
                  <span class="h-2 w-2 rounded-full" :style="{ backgroundColor: theme.accentColor }" />
                </span>
                <span>{{ theme.name }}</span>
              </span>
              <Check
                v-if="theme.id === pptStore.deck.themeId"
                class="h-3.5 w-3.5 text-teal-600"
                aria-hidden="true"
              />
            </button>
          </div>
        </div>

        <!-- Resume Generation Button when PAUSED -->
        <button
          v-if="pptStore.deck?.status === 'PAUSED'"
          type="button"
          data-testid="ppt-resume-btn"
          :disabled="turnStore.isRunning"
          class="inline-flex min-h-8 items-center gap-1.5 rounded-lg bg-amber-600 px-3 py-1 text-xs font-semibold text-white shadow-xs transition hover:bg-amber-700 disabled:opacity-50"
          @click="handleResumePaused"
        >
          <Play class="h-3.5 w-3.5 fill-current" aria-hidden="true" />
          <span>继续生成</span>
        </button>

        <!-- Download .pptx Button (aligned with WebAppCanvas download-source-btn style) -->
        <a
          v-if="pptStore.resolvedDownloadUrl"
          data-testid="ppt-download-link"
          :href="pptStore.resolvedDownloadUrl"
          download
          class="inline-flex min-h-8 items-center gap-1 rounded-lg border px-2.5 py-1.5 text-xs font-medium transition hover:shadow-2xs wa-surface"
          style="color: var(--wa-text-primary)"
        >
          <Download class="h-3.5 w-3.5" style="color: var(--wa-brand)" aria-hidden="true" />
          <span>下载 PPT</span>
        </a>

        <button
          type="button"
          data-testid="close-ppt-canvas-btn"
          aria-label="收起画布"
          class="inline-flex min-h-8 min-w-8 items-center justify-center rounded-lg p-1.5 transition hover:opacity-80"
          style="color: var(--wa-text-muted)"
          @click="pptStore.toggleCanvas(false)"
        >
          <X class="h-4 w-4" aria-hidden="true" />
        </button>
      </div>
    </header>

    <!-- Inspect Mode Active Hint Bar -->
    <div
      v-if="selectionStore.inspectMode && canInspectPpt"
      data-testid="ppt-inspect-hint-bar"
      role="status"
      class="flex flex-wrap items-center justify-between gap-2 border-b px-4 py-1.5 text-xs"
      style="background-color: var(--wa-brand-soft); border-color: var(--wa-border); color: var(--wa-brand-text)"
    >
      <span class="flex items-center gap-1.5">
        <MousePointerClick class="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
        <span>
          {{
            selectionStore.limitNotice ||
            '已开启区块点选：点击幻灯片中的任意内容块即可精准修改（最多 5 个，再次点击可取消）'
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

    <!-- Status / Feedback Banners -->
    <div
      v-if="pptStore.savingSlide || pptStore.switchingTheme"
      role="status"
      class="flex items-center gap-2 border-b px-4 py-2 text-xs"
      style="background-color: var(--wa-brand-soft); border-color: var(--wa-border); color: var(--wa-brand-text)"
    >
      <Loader2 class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
      <span>正在同步重渲染 .pptx…</span>
    </div>

    <div
      v-if="pptStore.actionError || pptStore.deck?.errorMsg"
      role="alert"
      class="flex items-center justify-between border-b border-red-500/30 bg-red-500/10 px-4 py-2 text-xs text-red-600 dark:text-red-300"
    >
      <span class="flex items-center gap-1.5">
        <AlertCircle class="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
        <span>{{ pptStore.actionError || pptStore.deck?.errorMsg }}</span>
      </span>
      <button
        v-if="pptStore.actionError"
        type="button"
        class="rounded px-1.5 py-0.5 font-medium hover:bg-red-500/15"
        @click="pptStore.actionError = null"
      >
        关闭
      </button>
    </div>

    <div
      v-else-if="pptStore.actionSuccess"
      role="status"
      class="flex items-center justify-between border-b border-emerald-500/30 bg-emerald-500/10 px-4 py-2 text-xs text-emerald-700 dark:text-emerald-300"
    >
      <span class="flex items-center gap-1.5">
        <CheckCircle2 class="h-3.5 w-3.5 shrink-0 text-emerald-500" aria-hidden="true" />
        <span>{{ pptStore.actionSuccess }}</span>
      </span>
      <button
        type="button"
        class="rounded px-1.5 py-0.5 font-medium hover:bg-emerald-500/15"
        @click="pptStore.actionSuccess = null"
      >
        关闭
      </button>
    </div>

    <!-- Main Workbench Body -->
    <div class="relative flex min-h-0 flex-1 overflow-hidden wa-canvas-bg">
      <!-- Loading State -->
      <div
        v-if="pptStore.loadingDeck && !pptStore.deck"
        class="wa-drafting-mat flex flex-1 flex-col items-center justify-center gap-2 text-xs"
        style="color: var(--wa-text-muted)"
      >
        <Loader2 class="h-5 w-5 animate-spin" style="color: var(--wa-text-primary)" aria-hidden="true" />
        <span>正在加载演示文稿工作台…</span>
      </div>

      <!-- Empty State -->
      <div
        v-else-if="!pptStore.deck"
        class="wa-drafting-mat flex flex-1 flex-col items-center justify-center gap-2 px-6 text-center text-xs"
        style="color: var(--wa-text-muted)"
      >
        <Presentation class="h-8 w-8 opacity-40" aria-hidden="true" />
        <p>在左侧输入主题或上传参考文档，AI 将先为您梳理大纲，再逐页生成演示文稿。</p>
      </div>

      <!-- Outline HITL Mode -->
      <PptOutlineEditor
        v-else-if="isOutlineMode"
        class="min-w-0 flex-1"
        @confirm-generate="submitAssistantAction"
      />

      <!-- Slides Preview & Stage Mode -->
      <template v-else>
        <!-- Left Thumbnail Rail -->
        <aside
          aria-label="幻灯片缩略图列表"
          class="w-44 shrink-0 space-y-2.5 overflow-y-auto border-r p-3 wa-sidebar-bg"
        >
          <button
            v-for="slide in pptStore.deck.slides"
            :key="slide.pageIndex"
            type="button"
            :data-testid="`ppt-thumb-${slide.pageIndex}`"
            class="group block w-full rounded-[10px] border p-1.5 text-left transition-colors"
            :class="
              slide.pageIndex === pptStore.activeSlide?.pageIndex
                ? 'wa-elevated'
                : 'opacity-85 hover:opacity-100 wa-surface'
            "
            :style="
              slide.pageIndex === pptStore.activeSlide?.pageIndex
                ? 'border-color: var(--wa-brand); box-shadow: 0 0 0 1px var(--wa-brand)'
                : undefined
            "
            @click="pptStore.selectPage(slide.pageIndex)"
          >
            <div class="mb-1 flex items-center justify-between gap-1 px-0.5">
              <span class="wa-num text-[10px] font-semibold" style="color: var(--wa-text-secondary)">
                P{{ slide.pageIndex }}
              </span>
              <span
                class="rounded-full px-1.5 py-0.5 text-[9.5px] font-medium"
                :class="slideStatusClass(slide.status)"
              >
                {{ slideStatusLabel(slide.status) }}
              </span>
            </div>

            <div class="pointer-events-none overflow-hidden rounded-lg border" style="border-color: var(--wa-border)">
              <PptSlideRenderer
                :slide="slide"
                :theme="pptStore.activeTheme"
                :total-slides="pptStore.deck.slides.length"
                compact
              />
            </div>

            <div class="mt-1 truncate px-0.5 text-[10.5px]" style="color: var(--wa-text-muted)">
              {{ slide.title }}
            </div>
          </button>
        </aside>

        <!-- Center 16:9 Main Stage on Furrow 8px drafting mat -->
        <div class="wa-drafting-mat flex min-w-0 flex-1 flex-col overflow-auto p-5">
          <div class="mx-auto flex w-full max-w-4xl flex-1 flex-col justify-center gap-4">
            <div
              v-if="pptStore.activeSlide"
              class="overflow-hidden rounded-[12px] border"
              style="border-color: var(--wa-text-primary); box-shadow: var(--wa-shadow-composer)"
            >
              <PptSlideRenderer
                :slide="pptStore.activeSlide"
                :theme="pptStore.activeTheme"
                :total-slides="pptStore.deck.slides.length"
                :inspect-mode="selectionStore.inspectMode && canInspectPpt"
                :selected-block-map="selectedBlockMapForActiveSlide"
                @select-block="handleSelectPptBlock"
              />
            </div>

            <!-- Speaker Notes Card -->
            <div
              v-if="pptStore.activeSlide?.speakerNotes"
              class="rounded-xl border px-4 py-2.5 text-xs leading-relaxed wa-elevated"
              style="color: var(--wa-text-secondary)"
            >
              <span class="mr-2 font-semibold" style="color: var(--wa-text-primary)">演讲备注：</span>
              <span>{{ pptStore.activeSlide.speakerNotes }}</span>
            </div>
          </div>
        </div>
      </template>
    </div>
  </div>
</template>
