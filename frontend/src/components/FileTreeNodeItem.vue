<script setup lang="ts">
import { computed, ref } from 'vue';
import { ChevronDown, ChevronRight, FileCode, Folder, FolderOpen } from 'lucide-vue-next';
import type { FileTreeNode } from '@/types/site';

const props = defineProps<{
  node: FileTreeNode;
  selectedPath: string | null;
  depth?: number;
}>();

const emit = defineEmits<{
  (e: 'select-file', path: string): void;
}>();

const expanded = ref((props.depth ?? 0) < 2);

const fileIconColor = computed(() => {
  const lower = props.node.name.toLowerCase();
  if (lower.endsWith('.vue')) return 'text-emerald-500';
  if (lower.endsWith('.ts') || lower.endsWith('.tsx')) return 'text-sky-500';
  if (lower.endsWith('.css')) return 'text-violet-500';
  if (lower.endsWith('.json')) return 'text-amber-500';
  if (lower.endsWith('.html')) return 'text-orange-500';
  return 'text-slate-400';
});

function handleClick(): void {
  if (props.node.type === 'directory') {
    expanded.value = !expanded.value;
  } else {
    emit('select-file', props.node.path);
  }
}
</script>

<template>
  <div>
    <button
      type="button"
      role="treeitem"
      :aria-expanded="node.type === 'directory' ? expanded : undefined"
      :aria-selected="node.type === 'file' ? selectedPath === node.path : undefined"
      :data-testid="`tree-node-${node.path}`"
      class="flex min-h-7 w-full items-center gap-1.5 rounded-lg px-2 py-1 text-left text-xs transition"
      :style="{
        paddingLeft: `${8 + (depth ?? 0) * 14}px`,
        backgroundColor:
          node.type === 'file' && selectedPath === node.path
            ? 'var(--wa-emerald-soft)'
            : undefined,
        color:
          node.type === 'file' && selectedPath === node.path
            ? 'var(--wa-emerald-text)'
            : 'var(--wa-text-primary)',
      }"
      :class="
        node.type === 'file' && selectedPath === node.path
          ? 'font-semibold'
          : 'hover:bg-slate-500/10'
      "
      @click="handleClick"
    >
      <template v-if="node.type === 'directory'">
        <ChevronDown
          v-if="expanded"
          class="h-3.5 w-3.5 shrink-0 opacity-60"
          aria-hidden="true"
        />
        <ChevronRight
          v-else
          class="h-3.5 w-3.5 shrink-0 opacity-60"
          aria-hidden="true"
        />
        <FolderOpen
          v-if="expanded"
          class="h-3.5 w-3.5 shrink-0 text-amber-500"
          aria-hidden="true"
        />
        <Folder
          v-else
          class="h-3.5 w-3.5 shrink-0 text-amber-500"
          aria-hidden="true"
        />
      </template>
      <template v-else>
        <span class="w-3.5 shrink-0" aria-hidden="true" />
        <FileCode
          class="h-3.5 w-3.5 shrink-0"
          :class="fileIconColor"
          aria-hidden="true"
        />
      </template>
      <span class="truncate font-mono">{{ node.name }}</span>
    </button>

    <div
      v-if="node.type === 'directory' && expanded && node.children?.length"
      role="group"
    >
      <FileTreeNodeItem
        v-for="child in node.children"
        :key="child.path"
        :node="child"
        :selected-path="selectedPath"
        :depth="(depth ?? 0) + 1"
        @select-file="emit('select-file', $event)"
      />
    </div>
  </div>
</template>
