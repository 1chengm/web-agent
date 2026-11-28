<script setup lang="ts">
import { computed } from 'vue';
import type { ArtifactBlock, MessageBlock } from '@/types/message';
import { buildRenderSegments } from '@/utils/blocks';
import ExecutionChain from './ExecutionChain.vue';
import MarkdownContent from './MarkdownContent.vue';
import VersionCard from './VersionCard.vue';

const props = defineProps<{
  blocks: MessageBlock[];
  activeVersion?: number | null;
  publishedVersion?: number | null;
  streaming?: boolean;
  elapsedMs?: number | null;
  liveStatusText?: string | null;
}>();

const emit = defineEmits<{
  (e: 'preview-artifact', block: ArtifactBlock): void;
}>();

const segments = computed(() => buildRenderSegments(props.blocks));

function sourceLabel(source: string): string {
  if (source === 'web-builder') return 'web-builder';
  if (source === 'main') return 'main';
  return source;
}

function sourceBadgeClass(source: string): string {
  return source === 'web-builder'
    ? 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300'
    : 'bg-blue-500/15 text-blue-700 dark:text-blue-300';
}
</script>

<template>
  <div class="min-w-0 max-w-full space-y-3.5">
    <template v-for="(seg, idx) in segments" :key="seg.key">
      <!-- Unified DeepSeek-style Execution Chain (Thinking + Tool Calls + Nested Sub-Agent) -->
      <ExecutionChain
        v-if="seg.kind === 'execution_chain'"
        :segment="seg"
        :streaming="streaming && idx === segments.length - 1"
        :elapsed-ms="idx === 0 ? elapsedMs : null"
        :live-status-text="streaming && idx === segments.length - 1 ? liveStatusText : null"
      />

      <!-- Structured Safe Markdown Text Block -->
      <MarkdownContent
        v-else-if="seg.kind === 'text'"
        :text="seg.text"
        :prefix-badge="seg.source !== 'main' ? sourceLabel(seg.source) : null"
        :prefix-badge-class="sourceBadgeClass(seg.source)"
      />

      <!-- Artifact / Version Card -->
      <VersionCard
        v-else-if="seg.kind === 'artifact'"
        :block="seg.block"
        :active-version="activeVersion"
        :published-version="publishedVersion"
        @preview="emit('preview-artifact', $event)"
      />
    </template>
  </div>
</template>
