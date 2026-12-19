<script setup lang="ts">
import { computed } from 'vue';
import {
  AppWindow,
  ArrowUpRight,
  CheckCircle2,
  FileCode,
  FileSpreadsheet,
  FileText,
  Image as ImageIcon,
  Loader2,
  PauseCircle,
  Presentation,
  XCircle,
} from 'lucide-vue-next';
import type { ArtifactBlock } from '@/types/message';

const props = defineProps<{
  block: ArtifactBlock;
  activeVersion?: number | null;
  publishedVersion?: number | null;
}>();

const emit = defineEmits<{
  (e: 'preview', block: ArtifactBlock): void;
}>();

const isPpt = computed(
  () => props.block.kind === 'ppt' || props.block.kind === 'ppt_file',
);

const isWorkspaceFile = computed(
  () => props.block.kind === 'workspace_file',
);

const fileFilename = computed(() =>
  typeof props.block.meta?.filename === 'string' && props.block.meta.filename.trim().length > 0
    ? props.block.meta.filename.trim()
    : props.block.title || `文件 #${props.block.artifactId}`,
);

const fileExtBadge = computed(() => {
  const ext = typeof props.block.meta?.extension === 'string' ? props.block.meta.extension.trim() : '';
  if (ext) return ext.toUpperCase();
  const name = fileFilename.value;
  const idx = name.lastIndexOf('.');
  return idx > 0 && idx < name.length - 1 ? name.slice(idx + 1).toUpperCase() : null;
});

const fileSizeText = computed(() => {
  const bytes = Number(props.block.meta?.sizeBytes ?? 0);
  if (!Number.isFinite(bytes) || bytes <= 0) return '';
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
});

const workspaceFileIcon = computed(() => {
  const mode = typeof props.block.meta?.previewMode === 'string' ? props.block.meta.previewMode.toLowerCase() : '';
  if (mode === 'image' || mode === 'svg') return ImageIcon;
  if (mode === 'table') return FileSpreadsheet;
  if (mode === 'code') return FileCode;
  return FileText;
});

const pptStage = computed(() =>
  typeof props.block.meta?.stage === 'string' ? props.block.meta.stage : '',
);

const pptDeckStatus = computed(() =>
  typeof props.block.meta?.deckStatus === 'string'
    ? props.block.meta.deckStatus.toUpperCase()
    : '',
);

const normalizedStatus = computed(() =>
  String(props.block.status ?? 'ready').toLowerCase(),
);

const isPptOutline = computed(
  () => isPpt.value && (pptStage.value === 'outline' || pptDeckStatus.value === 'OUTLINE_DRAFT'),
);
const isPptPaused = computed(
  () => isPpt.value && (pptStage.value === 'paused' || pptDeckStatus.value === 'PAUSED'),
);
const isGenerating = computed(
  () => normalizedStatus.value === 'generating' && !isPptOutline.value && !isPptPaused.value,
);
const isFailed = computed(() => normalizedStatus.value === 'failed');
const isReady = computed(
  () => !isGenerating.value && !isFailed.value && !isPptOutline.value && !isPptPaused.value,
);

const isDisabled = computed(() => {
  if (isPpt.value || isWorkspaceFile.value) {
    return isFailed.value;
  }
  return isFailed.value || (isGenerating.value && props.block.version == null);
});

const isActivePreview = computed(
  () =>
    !isPpt.value &&
    !isWorkspaceFile.value &&
    props.block.version != null &&
    props.activeVersion != null &&
    props.block.version === props.activeVersion,
);

const isPublished = computed(
  () =>
    !isPpt.value &&
    !isWorkspaceFile.value &&
    props.block.version != null &&
    props.publishedVersion != null &&
    props.block.version === props.publishedVersion,
);

const pptProgressText = computed(() => {
  const ready = props.block.meta?.readyPages;
  const total = props.block.meta?.totalPages ?? props.block.meta?.slideCount;
  if (ready != null && total != null) {
    return `正在逐页生成幻灯片 (${ready}/${total}) · 点击查看实时进度`;
  }
  return '正在逐页生成幻灯片并渲染 .pptx…';
});

const pptSlideCountBadge = computed(() => {
  const count = props.block.meta?.slideCount ?? props.block.meta?.totalPages;
  return count != null && Number(count) > 0 ? `${count} 页` : null;
});

const cardTestId = computed(() =>
  isPpt.value
    ? `ppt-artifact-card-${props.block.artifactId || 'draft'}`
    : isWorkspaceFile.value
      ? `workspace-file-card-${props.block.artifactId || 'file'}`
      : `version-card-v${props.block.version ?? 'pending'}`,
);

function handleClick(): void {
  if (isDisabled.value) return;
  emit('preview', props.block);
}
</script>

<template>
  <button
    type="button"
    :data-testid="cardTestId"
    :disabled="isDisabled"
    :title="block.previewUrl || undefined"
    class="group flex w-full items-center justify-between gap-3 rounded-xl border px-3.5 py-2.5 text-left transition disabled:cursor-not-allowed"
    :class="
      isFailed
        ? 'border-red-500/30 bg-red-500/5'
        : 'wa-elevated hover:border-slate-300 hover:shadow-2xs dark:hover:border-slate-600'
    "
    :style="
      isActivePreview
        ? 'border-color: color-mix(in oklab, var(--wa-brand) 38%, transparent)'
        : undefined
    "
    @click="handleClick"
  >
    <div class="flex min-w-0 items-center gap-3">
      <div
        class="flex h-8.5 w-8.5 shrink-0 items-center justify-center rounded-lg"
        :class="
          isFailed
            ? 'bg-red-500/12 text-red-500'
            : isGenerating || isPptOutline || isPptPaused
              ? 'bg-amber-500/12 text-amber-600 dark:text-amber-400'
              : isPpt
                ? 'bg-teal-500/12 text-teal-700 dark:text-teal-300'
                : isWorkspaceFile
                  ? 'bg-emerald-500/12 text-emerald-700 dark:text-emerald-300'
                  : 'wa-subtle'
        "
        :style="!isFailed && !isGenerating && !isPpt && !isWorkspaceFile ? 'color: var(--wa-text-secondary)' : undefined"
      >
        <Loader2 v-if="isGenerating" class="h-4 w-4 animate-spin" aria-hidden="true" />
        <XCircle v-else-if="isFailed" class="h-4 w-4" aria-hidden="true" />
        <PauseCircle v-else-if="isPptPaused" class="h-4 w-4" aria-hidden="true" />
        <Presentation v-else-if="isPpt" class="h-4 w-4" aria-hidden="true" />
        <component :is="workspaceFileIcon" v-else-if="isWorkspaceFile" class="h-4 w-4" aria-hidden="true" />
        <AppWindow v-else class="h-4 w-4" aria-hidden="true" />
      </div>

      <div class="min-w-0">
        <div class="flex flex-wrap items-center gap-1.5">
          <span class="truncate text-[13.5px] font-medium" style="color: var(--wa-text-primary)">
            {{
              block.title ||
              (isPpt
                ? isPptOutline
                  ? 'PPT 演示文稿大纲'
                  : 'PPT 演示文稿'
                : isWorkspaceFile
                  ? fileFilename
                  : 'Web 应用构建产物')
            }}
          </span>

          <template v-if="isWorkspaceFile">
            <span
              v-if="fileExtBadge"
              class="rounded px-1.5 py-0.5 font-mono text-[10.5px] font-medium wa-subtle"
              style="color: var(--wa-text-secondary)"
            >
              {{ fileExtBadge }}
            </span>
            <span
              v-if="fileSizeText"
              class="text-[11px]"
              style="color: var(--wa-text-muted)"
            >
              {{ fileSizeText }}
            </span>
          </template>

          <template v-else-if="isPpt">
            <span
              v-if="isPptOutline"
              class="rounded-full bg-amber-500/15 px-2 py-0.5 text-[11px] font-medium text-amber-700 dark:text-amber-300"
            >
              大纲待确认
            </span>
            <span
              v-else-if="isPptPaused"
              class="rounded-full bg-amber-500/15 px-2 py-0.5 text-[11px] font-medium text-amber-700 dark:text-amber-300"
            >
              已暂停
            </span>
            <span
              v-else-if="pptSlideCountBadge"
              class="rounded px-1.5 py-0.5 font-mono text-[11px] font-medium wa-subtle"
              style="color: var(--wa-text-secondary)"
            >
              {{ pptSlideCountBadge }}
            </span>
          </template>

          <template v-else>
            <span
              v-if="block.version != null"
              class="rounded px-1.5 py-0.5 font-mono text-[11px] font-medium wa-subtle"
              style="color: var(--wa-text-secondary)"
            >
              v{{ block.version }}
            </span>
            <span
              v-if="isActivePreview"
              class="inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-[11px] font-medium"
              style="background-color: var(--wa-brand-soft); color: var(--wa-brand-text)"
            >
              <span class="h-1.5 w-1.5 rounded-full" style="background-color: var(--wa-brand)" aria-hidden="true" />
              <span>当前预览</span>
            </span>
            <span
              v-if="isPublished"
              class="inline-flex items-center gap-0.5 rounded-full px-2 py-0.5 text-[11px] font-medium"
              style="background-color: var(--wa-emerald-soft); color: var(--wa-emerald-text)"
            >
              <CheckCircle2 class="h-3 w-3" aria-hidden="true" />
              已发布
            </span>
          </template>
        </div>

        <p class="mt-0.5 truncate text-xs" style="color: var(--wa-text-muted)">
          <template v-if="isWorkspaceFile">
            <template v-if="block.meta?.description">{{ block.meta.description }} · 点击在画布中预览或下载</template>
            <template v-else>{{ fileFilename }} · 点击在右侧画布中预览或下载</template>
          </template>
          <template v-else-if="isPpt">
            <template v-if="isPptOutline">点击在右侧大纲编辑器查看、微调并确认生成全部页面</template>
            <template v-else-if="isPptPaused">已保留已完成页面 · 点击打开画布继续生成剩余页面</template>
            <template v-else-if="isGenerating">{{ pptProgressText }}</template>
            <template v-else-if="isFailed">生成失败：{{ block.meta?.errorMsg ?? block.meta?.error ?? '请重试' }}</template>
            <template v-else>原生可编辑演示文稿 · 点击打开画布预览、微调或下载 .pptx</template>
          </template>
          <template v-else>
            <template v-if="isGenerating">正在构建并打包可预览版本…</template>
            <template v-else-if="isFailed">构建失败：{{ block.meta?.error ?? '请查看构建日志' }}</template>
            <template v-else>Vue 3 应用 · 点击切换画布预览与源码</template>
          </template>
        </p>
      </div>
    </div>

    <div
      v-if="isReady || isPptOutline || isPptPaused || (isPpt && isGenerating)"
      class="flex shrink-0 items-center gap-1 rounded-lg px-2.5 py-1 text-xs font-medium transition group-hover:bg-black/[0.04] dark:group-hover:bg-white/[0.06]"
      style="color: var(--wa-text-secondary)"
    >
      <span>{{ isPptOutline ? '编辑大纲' : isPptPaused ? '继续' : '预览' }}</span>
      <ArrowUpRight class="h-3.5 w-3.5 opacity-70 transition-transform group-hover:translate-x-0.5 group-hover:-translate-y-0.5" aria-hidden="true" />
    </div>
  </button>
</template>
