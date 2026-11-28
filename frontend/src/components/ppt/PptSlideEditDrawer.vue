<script setup lang="ts">
import { ref, watch } from 'vue';
import { Loader2, MessageSquare, Plus, Save, Trash2, X } from 'lucide-vue-next';
import { usePptStore } from '@/stores/ppt';
import type { PptBlock, PptSlide } from '@/types/ppt';

const props = defineProps<{
  slide: PptSlide;
}>();

const emit = defineEmits<{
  (e: 'close'): void;
}>();

const pptStore = usePptStore();
const draft = ref<PptSlide>(cloneSlide(props.slide));

function cloneSlide(source: PptSlide): PptSlide {
  return JSON.parse(JSON.stringify(source)) as PptSlide;
}

watch(
  () => [props.slide.pageIndex, props.slide.title, pptStore.deck?.revision],
  () => {
    draft.value = cloneSlide(props.slide);
  },
  { immediate: true },
);

function addBullet(block: PptBlock): void {
  if (!block.items) block.items = [];
  block.items.push('');
}

function removeBullet(block: PptBlock, idx: number): void {
  block.items?.splice(idx, 1);
}

function addTableRow(block: PptBlock): void {
  const cols = block.headers?.length || block.rows?.[0]?.length || 2;
  if (!block.rows) block.rows = [];
  block.rows.push(Array.from({ length: cols }, () => ''));
}

function removeTableRow(block: PptBlock, rowIdx: number): void {
  block.rows?.splice(rowIdx, 1);
}

async function handleSave(): Promise<void> {
  const updated = await pptStore.saveSlide(draft.value);
  if (updated) {
    emit('close');
  }
}
</script>

<template>
  <aside
    data-testid="ppt-slide-edit-drawer"
    aria-label="结构化微调本页"
    class="flex h-full w-full max-w-md flex-col border-l shadow-2xl wa-elevated"
    style="border-color: var(--wa-border)"
  >
    <header
      class="flex items-center justify-between border-b px-4 py-3"
      style="border-color: var(--wa-border)"
    >
      <div>
        <h3 class="text-sm font-semibold" style="color: var(--wa-text-primary)">
          微调第 {{ draft.pageIndex }} 页内容
        </h3>
        <p class="text-[11px]" style="color: var(--wa-text-muted)">
          保存后将自动同步重渲染最新 .pptx 文件
        </p>
      </div>
      <button
        type="button"
        aria-label="关闭编辑抽屉"
        class="rounded-lg p-1.5 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.06]"
        style="color: var(--wa-text-muted)"
        @click="emit('close')"
      >
        <X class="h-4 w-4" aria-hidden="true" />
      </button>
    </header>

    <div class="min-h-0 flex-1 space-y-4 overflow-y-auto px-4 py-4">
      <!-- Slide Title & Speaker Notes -->
      <div class="space-y-3 rounded-xl border p-3 wa-surface">
        <div>
          <label
            for="slide-edit-title"
            class="mb-1 block text-xs font-medium"
            style="color: var(--wa-text-secondary)"
          >
            页面标题
          </label>
          <input
            id="slide-edit-title"
            v-model="draft.title"
            data-testid="slide-edit-title-input"
            type="text"
            class="w-full rounded-lg border px-2.5 py-1.5 text-xs outline-none wa-elevated"
            style="color: var(--wa-text-primary)"
          />
        </div>

        <div>
          <label
            for="slide-edit-notes"
            class="mb-1 block text-xs font-medium"
            style="color: var(--wa-text-secondary)"
          >
            演讲者备注
          </label>
          <textarea
            id="slide-edit-notes"
            v-model="draft.speakerNotes"
            rows="2"
            placeholder="补充口播要点…"
            class="w-full rounded-lg border px-2.5 py-1.5 text-xs outline-none wa-elevated"
            style="color: var(--wa-text-primary)"
          />
        </div>
      </div>

      <!-- Structured Block Forms -->
      <div
        v-for="(block, bIdx) in draft.blocks"
        :key="block.id"
        class="space-y-2.5 rounded-xl border p-3 wa-surface"
      >
        <div class="flex items-center justify-between gap-2">
          <span class="text-xs font-semibold" style="color: var(--wa-text-primary)">
            区块 #{{ bIdx + 1 }} · {{ block.type }}
          </span>
          <span class="font-mono text-[10px]" style="color: var(--wa-text-muted)">
            {{ block.id }}
          </span>
        </div>

        <div v-if="block.title !== undefined">
          <label class="mb-1 block text-[11px]" style="color: var(--wa-text-muted)">
            区块标题
          </label>
          <input
            v-model="block.title"
            type="text"
            class="w-full rounded-lg border px-2.5 py-1 text-xs outline-none wa-elevated"
            style="color: var(--wa-text-primary)"
          />
        </div>

        <!-- Bullets / Timeline -->
        <div v-if="block.type === 'bullets' || block.type === 'timeline'" class="space-y-1.5">
          <div
            v-for="(_, iIdx) in block.items ?? []"
            :key="`${block.id}-edit-item-${iIdx}`"
            class="flex items-center gap-1.5"
          >
            <input
              v-model="block.items![iIdx]"
              type="text"
              class="min-w-0 flex-1 rounded-lg border px-2.5 py-1 text-xs outline-none wa-elevated"
              style="color: var(--wa-text-primary)"
            />
            <button
              type="button"
              aria-label="删除此条"
              class="rounded p-1 text-red-500 hover:bg-red-500/10"
              @click="removeBullet(block, iIdx)"
            >
              <Trash2 class="h-3 w-3" aria-hidden="true" />
            </button>
          </div>
          <button
            type="button"
            class="inline-flex items-center gap-1 text-[11px] font-medium"
            style="color: var(--wa-brand-text)"
            @click="addBullet(block)"
          >
            <Plus class="h-3 w-3" aria-hidden="true" />
            <span>新增要点</span>
          </button>
        </div>

        <!-- Table -->
        <div v-else-if="block.type === 'table'" class="space-y-2">
          <div v-if="block.headers?.length" class="grid gap-1.5" :style="{ gridTemplateColumns: `repeat(${block.headers.length}, minmax(0, 1fr))` }">
            <input
              v-for="(_, hIdx) in block.headers"
              :key="`th-${hIdx}`"
              v-model="block.headers[hIdx]"
              type="text"
              class="rounded border px-2 py-1 text-[11px] font-semibold outline-none wa-elevated"
              style="color: var(--wa-text-primary)"
            />
          </div>
          <div
            v-for="(row, rIdx) in block.rows ?? []"
            :key="`tr-${rIdx}`"
            class="flex items-center gap-1"
          >
            <div class="grid min-w-0 flex-1 gap-1" :style="{ gridTemplateColumns: `repeat(${row.length}, minmax(0, 1fr))` }">
              <input
                v-for="(_, cIdx) in row"
                :key="`td-${rIdx}-${cIdx}`"
                v-model="row[cIdx]"
                type="text"
                class="rounded border px-2 py-1 text-[11px] outline-none wa-elevated"
                style="color: var(--wa-text-secondary)"
              />
            </div>
            <button
              type="button"
              aria-label="删除表格行"
              class="rounded p-1 text-red-500 hover:bg-red-500/10"
              @click="removeTableRow(block, rIdx)"
            >
              <Trash2 class="h-3 w-3" aria-hidden="true" />
            </button>
          </div>
          <button
            type="button"
            class="inline-flex items-center gap-1 text-[11px] font-medium"
            style="color: var(--wa-brand-text)"
            @click="addTableRow(block)"
          >
            <Plus class="h-3 w-3" aria-hidden="true" />
            <span>新增表格行</span>
          </button>
        </div>

        <!-- KPI -->
        <div v-else-if="block.type === 'kpi'" class="space-y-2">
          <template v-if="block.kpis?.length">
            <div
              v-for="(kpi, kIdx) in block.kpis"
              :key="`kpi-${kIdx}`"
              class="grid grid-cols-2 gap-1.5"
            >
              <input
                v-model="kpi.value"
                type="text"
                placeholder="指标值"
                class="rounded-lg border px-2 py-1 text-xs font-semibold outline-none wa-elevated"
              />
              <input
                v-model="kpi.label"
                type="text"
                placeholder="指标名称"
                class="rounded-lg border px-2 py-1 text-xs outline-none wa-elevated"
              />
            </div>
          </template>
          <div v-else class="grid grid-cols-2 gap-1.5">
            <input
              v-model="block.kpiValue"
              type="text"
              placeholder="核心数值"
              class="rounded-lg border px-2 py-1 text-xs font-semibold outline-none wa-elevated"
            />
            <input
              v-model="block.kpiLabel"
              type="text"
              placeholder="指标说明"
              class="rounded-lg border px-2 py-1 text-xs outline-none wa-elevated"
            />
          </div>
        </div>

        <!-- Chart labels/values -->
        <div v-else-if="block.type === 'chart' && block.chart" class="space-y-2">
          <input
            v-model="block.chart.title"
            type="text"
            placeholder="图表标题"
            class="w-full rounded-lg border px-2.5 py-1 text-xs outline-none wa-elevated"
          />
          <div
            v-for="(_, cIdx) in block.chart.categories"
            :key="`chart-cat-${cIdx}`"
            class="grid grid-cols-2 gap-1.5"
          >
            <input
              v-model="block.chart.categories[cIdx]"
              type="text"
              placeholder="类目"
              class="rounded-lg border px-2 py-1 text-xs outline-none wa-elevated"
            />
            <input
              v-if="block.chart.series[0]"
              v-model.number="block.chart.series[0].values[cIdx]"
              type="number"
              class="rounded-lg border px-2 py-1 text-xs outline-none wa-elevated"
            />
          </div>
        </div>

        <!-- Image -->
        <div v-else-if="block.type === 'image'" class="space-y-1.5">
          <input
            v-model="block.caption"
            type="text"
            placeholder="图片说明文字"
            class="w-full rounded-lg border px-2.5 py-1 text-xs outline-none wa-elevated"
          />
          <textarea
            v-model="block.imagePrompt"
            rows="2"
            placeholder="画面描述提示词"
            class="w-full rounded-lg border px-2.5 py-1 text-xs outline-none wa-elevated"
          />
        </div>

        <!-- Default Text / Quote -->
        <div v-else>
          <textarea
            v-model="block.text"
            rows="3"
            class="w-full rounded-lg border px-2.5 py-1.5 text-xs leading-relaxed outline-none wa-elevated"
            style="color: var(--wa-text-primary)"
          />
        </div>
      </div>

      <!-- Guidance Note -->
      <div
        class="flex items-start gap-2 rounded-xl border border-dashed px-3 py-2.5 text-[11px] leading-relaxed"
        style="border-color: var(--wa-border-strong); color: var(--wa-text-muted)"
      >
        <MessageSquare class="mt-0.5 h-3.5 w-3.5 shrink-0" aria-hidden="true" />
        <span>需要大幅改版、调整版式或更换图表类型，请直接在左侧对话描述，AI 将自动同步更新。</span>
      </div>
    </div>

    <footer
      class="flex items-center justify-end gap-2 border-t px-4 py-3"
      style="border-color: var(--wa-border)"
    >
      <button
        type="button"
        :disabled="pptStore.savingSlide"
        class="rounded-xl border px-3 py-1.5 text-xs font-medium wa-surface"
        style="color: var(--wa-text-secondary)"
        @click="emit('close')"
      >
        取消
      </button>
      <button
        type="button"
        data-testid="slide-edit-save-btn"
        :disabled="pptStore.savingSlide"
        class="inline-flex min-h-8 items-center gap-1.5 rounded-xl px-3.5 py-1.5 text-xs font-semibold text-white shadow-xs transition disabled:opacity-60"
        style="background-color: var(--wa-brand)"
        @click="handleSave"
      >
        <Loader2 v-if="pptStore.savingSlide" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
        <Save v-else class="h-3.5 w-3.5" aria-hidden="true" />
        <span>{{ pptStore.savingSlide ? '正在同步重渲染 .pptx…' : '保存并同步重渲染' }}</span>
      </button>
    </footer>
  </aside>
</template>
