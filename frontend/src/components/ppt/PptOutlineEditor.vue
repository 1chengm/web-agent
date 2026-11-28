<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import {
  ArrowDown,
  ArrowUp,
  Check,
  Loader2,
  Plus,
  Save,
  Sparkles,
  Trash2,
} from 'lucide-vue-next';
import { usePptStore } from '@/stores/ppt';
import type { PptOutline, PptOutlineSlide } from '@/types/ppt';

const emit = defineEmits<{
  (e: 'confirm-generate', prompt: string): void;
}>();

const pptStore = usePptStore();

const draftTitle = ref('');
const draftThemeId = ref('editorial');
const draftSlides = ref<PptOutlineSlide[]>([]);
const isDirty = ref(false);

function cloneFromDeck(): void {
  const deck = pptStore.deck;
  if (!deck) return;
  draftTitle.value = deck.outline?.title || deck.title || '未命名演示文稿';
  draftThemeId.value = deck.themeId || deck.outline?.themeId || 'editorial';
  draftSlides.value = (deck.outline?.slides ?? []).map((s, idx) => ({
    ...s,
    pageIndex: idx + 1,
    keyPoints: [...(s.keyPoints ?? [])],
  }));
  isDirty.value = false;
}

watch(
  () => [pptStore.deck?.id, pptStore.deck?.revision, pptStore.deck?.outline],
  () => {
    cloneFromDeck();
  },
  { immediate: true },
);

const canConfirm = computed(
  () => draftSlides.value.length > 0 && !pptStore.savingOutline && !pptStore.switchingTheme,
);

function reindexSlides(): void {
  draftSlides.value = draftSlides.value.map((s, idx) => ({
    ...s,
    pageIndex: idx + 1,
  }));
  isDirty.value = true;
}

function moveSlide(idx: number, delta: -1 | 1): void {
  const target = idx + delta;
  if (target < 0 || target >= draftSlides.value.length) return;
  const copy = [...draftSlides.value];
  const [item] = copy.splice(idx, 1);
  copy.splice(target, 0, item);
  draftSlides.value = copy;
  reindexSlides();
}

function addSlide(): void {
  draftSlides.value.push({
    pageIndex: draftSlides.value.length + 1,
    title: `新增页面 ${draftSlides.value.length + 1}`,
    keyPoints: ['核心要点说明'],
  });
  isDirty.value = true;
}

function removeSlide(idx: number): void {
  if (draftSlides.value.length <= 1) return;
  draftSlides.value.splice(idx, 1);
  reindexSlides();
}

function addPoint(slideIdx: number): void {
  draftSlides.value[slideIdx].keyPoints.push('');
  isDirty.value = true;
}

function removePoint(slideIdx: number, pointIdx: number): void {
  draftSlides.value[slideIdx].keyPoints.splice(pointIdx, 1);
  isDirty.value = true;
}

function buildOutlinePayload(): PptOutline {
  const base = pptStore.deck?.outline;
  return {
    ...(base ?? {}),
    title: draftTitle.value.trim() || '未命名演示文稿',
    themeId: draftThemeId.value,
    slides: draftSlides.value.map((s, idx) => ({
      ...s,
      pageIndex: idx + 1,
      title: s.title.trim() || `第 ${idx + 1} 页`,
      keyPoints: s.keyPoints.map((p) => p.trim()).filter((p) => p.length > 0),
    })),
  };
}

async function handleSave(): Promise<boolean> {
  const updated = await pptStore.saveOutline(buildOutlinePayload(), {
    title: draftTitle.value.trim() || '未命名演示文稿',
    themeId: draftThemeId.value,
  });
  if (updated) {
    isDirty.value = false;
    return true;
  }
  return false;
}

async function handleConfirmAndGenerate(): Promise<void> {
  if (isDirty.value) {
    const saved = await handleSave();
    if (!saved) return;
  }
  const title = draftTitle.value.trim() || '该演示文稿';
  emit(
    'confirm-generate',
    `大纲已确认，请按照当前大纲（共 ${draftSlides.value.length} 页，《${title}》，主题：${draftThemeId.value}）生成全部 PPT 页面并导出。`,
  );
}
</script>

<template>
  <div
    data-testid="ppt-outline-editor"
    class="flex h-full min-h-0 flex-col overflow-hidden"
  >
    <div class="min-h-0 flex-1 space-y-5 overflow-y-auto px-5 py-4">
      <!-- Deck Title & Theme Picker -->
      <section class="space-y-3 rounded-2xl border p-4 wa-elevated">
        <div>
          <label
            for="ppt-outline-deck-title"
            class="mb-1.5 block text-xs font-semibold"
            style="color: var(--wa-text-secondary)"
          >
            演示文稿标题
          </label>
          <input
            id="ppt-outline-deck-title"
            v-model="draftTitle"
            data-testid="outline-deck-title-input"
            type="text"
            class="w-full rounded-xl border px-3 py-2 text-sm font-medium outline-none transition focus:border-teal-600 wa-surface"
            style="color: var(--wa-text-primary)"
            @input="isDirty = true"
          />
        </div>

        <div v-if="pptStore.themes.length > 0">
          <div class="mb-2 text-xs font-semibold" style="color: var(--wa-text-secondary)">
            选择视觉主题
          </div>
          <div class="grid grid-cols-2 gap-2 sm:grid-cols-4">
            <button
              v-for="theme in pptStore.themes"
              :key="theme.id"
              type="button"
              :data-testid="`outline-theme-${theme.id}`"
              :aria-pressed="draftThemeId === theme.id"
              class="flex flex-col gap-1.5 rounded-xl border p-2.5 text-left transition"
              :class="
                draftThemeId === theme.id
                  ? 'ring-2 ring-teal-600/40'
                  : 'opacity-85 hover:opacity-100'
              "
              :style="{
                borderColor: draftThemeId === theme.id ? theme.accentColor : 'var(--wa-border)',
                backgroundColor: 'var(--wa-bg-surface)',
              }"
              @click="
                draftThemeId = theme.id;
                isDirty = true;
              "
            >
              <div class="flex items-center justify-between gap-1">
                <div class="flex items-center gap-1">
                  <span
                    class="h-3.5 w-3.5 rounded-full border"
                    :style="{ backgroundColor: theme.bgColor, borderColor: theme.borderColor }"
                  />
                  <span
                    class="h-3.5 w-3.5 rounded-full"
                    :style="{ backgroundColor: theme.accentColor }"
                  />
                </div>
                <Check
                  v-if="draftThemeId === theme.id"
                  class="h-3.5 w-3.5 text-teal-600"
                  aria-hidden="true"
                />
              </div>
              <span class="truncate text-xs font-semibold" style="color: var(--wa-text-primary)">
                {{ theme.name }}
              </span>
            </button>
          </div>
        </div>
      </section>

      <!-- Outline Slides List -->
      <section class="space-y-3">
        <div class="flex items-center justify-between">
          <h3 class="text-xs font-semibold" style="color: var(--wa-text-secondary)">
            页面结构（共 {{ draftSlides.length }} 页）
          </h3>
          <button
            type="button"
            data-testid="outline-add-slide-btn"
            class="inline-flex items-center gap-1 rounded-lg border px-2.5 py-1 text-xs font-medium transition hover:shadow-2xs wa-surface"
            style="color: var(--wa-text-primary)"
            @click="addSlide"
          >
            <Plus class="h-3.5 w-3.5" aria-hidden="true" />
            <span>新增一页</span>
          </button>
        </div>

        <div
          v-for="(slide, sIdx) in draftSlides"
          :key="`outline-slide-${sIdx}`"
          class="rounded-2xl border p-3.5 transition wa-elevated"
        >
          <div class="flex items-center gap-2">
            <span
              class="inline-flex h-6 w-6 shrink-0 items-center justify-center rounded-lg font-mono text-xs font-semibold wa-subtle"
              style="color: var(--wa-text-secondary)"
            >
              {{ sIdx + 1 }}
            </span>

            <input
              v-model="slide.title"
              :data-testid="`outline-slide-title-${sIdx}`"
              type="text"
              placeholder="页面标题"
              class="min-w-0 flex-1 rounded-lg border px-2.5 py-1 text-xs font-semibold outline-none wa-surface"
              style="color: var(--wa-text-primary)"
              @input="isDirty = true"
            />

            <div class="flex shrink-0 items-center gap-0.5">
              <button
                type="button"
                aria-label="上移一页"
                :disabled="sIdx === 0"
                class="rounded-lg p-1 transition hover:bg-black/[0.05] disabled:opacity-30 dark:hover:bg-white/[0.06]"
                style="color: var(--wa-text-muted)"
                @click="moveSlide(sIdx, -1)"
              >
                <ArrowUp class="h-3.5 w-3.5" aria-hidden="true" />
              </button>
              <button
                type="button"
                aria-label="下移一页"
                :disabled="sIdx === draftSlides.length - 1"
                class="rounded-lg p-1 transition hover:bg-black/[0.05] disabled:opacity-30 dark:hover:bg-white/[0.06]"
                style="color: var(--wa-text-muted)"
                @click="moveSlide(sIdx, 1)"
              >
                <ArrowDown class="h-3.5 w-3.5" aria-hidden="true" />
              </button>
              <button
                type="button"
                aria-label="删除该页"
                :disabled="draftSlides.length <= 1"
                class="rounded-lg p-1 text-red-500 transition hover:bg-red-500/10 disabled:opacity-30"
                @click="removeSlide(sIdx)"
              >
                <Trash2 class="h-3.5 w-3.5" aria-hidden="true" />
              </button>
            </div>
          </div>

          <div class="mt-2.5 space-y-1.5 pl-8">
            <div
              v-for="(_, pIdx) in slide.keyPoints"
              :key="`pt-${sIdx}-${pIdx}`"
              class="flex items-center gap-1.5"
            >
              <span class="h-1.5 w-1.5 shrink-0 rounded-full bg-teal-600/70" aria-hidden="true" />
              <input
                v-model="slide.keyPoints[pIdx]"
                type="text"
                placeholder="输入核心要点…"
                class="min-w-0 flex-1 rounded-lg border px-2.5 py-1 text-xs outline-none wa-surface"
                style="color: var(--wa-text-secondary)"
                @input="isDirty = true"
              />
              <button
                type="button"
                aria-label="删除要点"
                class="rounded p-1 opacity-60 transition hover:bg-red-500/10 hover:text-red-500 hover:opacity-100"
                style="color: var(--wa-text-muted)"
                @click="removePoint(sIdx, pIdx)"
              >
                <Trash2 class="h-3 w-3" aria-hidden="true" />
              </button>
            </div>

            <button
              type="button"
              class="inline-flex items-center gap-1 pt-0.5 text-[11px] font-medium transition hover:opacity-80"
              style="color: var(--wa-brand-text)"
              @click="addPoint(sIdx)"
            >
              <Plus class="h-3 w-3" aria-hidden="true" />
              <span>添加要点</span>
            </button>
          </div>
        </div>
      </section>
    </div>

    <!-- Sticky Bottom Action Bar -->
    <footer
      class="flex flex-wrap items-center justify-between gap-2 border-t px-5 py-3 wa-glass-header"
    >
      <button
        type="button"
        data-testid="outline-save-btn"
        :disabled="!isDirty || pptStore.savingOutline"
        class="inline-flex min-h-9 items-center gap-1.5 rounded-xl border px-3.5 py-1.5 text-xs font-medium transition hover:shadow-2xs disabled:cursor-not-allowed disabled:opacity-45 wa-surface"
        style="color: var(--wa-text-primary)"
        @click="handleSave"
      >
        <Loader2 v-if="pptStore.savingOutline" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
        <Save v-else class="h-3.5 w-3.5" aria-hidden="true" />
        <span>{{ isDirty ? '保存大纲修改' : '大纲已同步' }}</span>
      </button>

      <button
        type="button"
        data-testid="confirm-outline-generate-btn"
        :disabled="!canConfirm"
        class="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-gradient-to-r from-[#183153] via-[#0D6E76] to-[#0D6E76] px-4 py-1.5 text-xs font-semibold text-white shadow-sm transition hover:opacity-95 disabled:cursor-not-allowed disabled:opacity-50"
        @click="handleConfirmAndGenerate"
      >
        <Loader2 v-if="pptStore.savingOutline" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
        <Sparkles v-else class="h-3.5 w-3.5" aria-hidden="true" />
        <span>确认大纲并生成全部页面</span>
      </button>
    </footer>
  </div>
</template>
