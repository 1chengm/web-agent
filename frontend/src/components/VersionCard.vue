<script setup lang="ts">
import { computed } from 'vue';
import { AppWindow, ArrowUpRight, CheckCircle2, Loader2, XCircle } from 'lucide-vue-next';
import type { ArtifactBlock } from '@/types/message';

const props = defineProps<{
  block: ArtifactBlock;
  activeVersion?: number | null;
  publishedVersion?: number | null;
}>();

const emit = defineEmits<{
  (e: 'preview', block: ArtifactBlock): void;
}>();

const normalizedStatus = computed(() =>
  String(props.block.status ?? 'ready').toLowerCase(),
);

const isGenerating = computed(() => normalizedStatus.value === 'generating');
const isFailed = computed(() => normalizedStatus.value === 'failed');
const isReady = computed(() => !isGenerating.value && !isFailed.value);
const isDisabled = computed(
  () => isFailed.value || (isGenerating.value && props.block.version == null),
);

const isActivePreview = computed(
  () =>
    props.block.version != null &&
    props.activeVersion != null &&
    props.block.version === props.activeVersion,
);

const isPublished = computed(
  () =>
    props.block.version != null &&
    props.publishedVersion != null &&
    props.block.version === props.publishedVersion,
);

function handleClick(): void {
  if (isDisabled.value) return;
  emit('preview', props.block);
}
</script>

<template>
  <button
    type="button"
    :data-testid="`version-card-v${block.version ?? 'pending'}`"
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
            : isGenerating
              ? 'bg-amber-500/12 text-amber-500'
              : 'wa-subtle'
        "
        :style="!isFailed && !isGenerating ? 'color: var(--wa-text-secondary)' : undefined"
      >
        <Loader2 v-if="isGenerating" class="h-4 w-4 animate-spin" aria-hidden="true" />
        <XCircle v-else-if="isFailed" class="h-4 w-4" aria-hidden="true" />
        <AppWindow v-else class="h-4 w-4" aria-hidden="true" />
      </div>

      <div class="min-w-0">
        <div class="flex flex-wrap items-center gap-1.5">
          <span class="truncate text-[13.5px] font-medium" style="color: var(--wa-text-primary)">
            {{ block.title || 'Web 应用构建产物' }}
          </span>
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
        </div>

        <p class="mt-0.5 truncate text-xs" style="color: var(--wa-text-muted)">
          <template v-if="isGenerating">正在构建并打包可预览版本…</template>
          <template v-else-if="isFailed">构建失败：{{ block.meta?.error ?? '请查看构建日志' }}</template>
          <template v-else>Vue 3 应用 · 点击切换画布预览与源码</template>
        </p>
      </div>
    </div>

    <div
      v-if="isReady"
      class="flex shrink-0 items-center gap-1 rounded-lg px-2.5 py-1 text-xs font-medium transition group-hover:bg-black/[0.04] dark:group-hover:bg-white/[0.06]"
      style="color: var(--wa-text-secondary)"
    >
      <span>预览</span>
      <ArrowUpRight class="h-3.5 w-3.5 opacity-70 transition-transform group-hover:translate-x-0.5 group-hover:-translate-y-0.5" aria-hidden="true" />
    </div>
  </button>
</template>
