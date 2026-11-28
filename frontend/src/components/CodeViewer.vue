<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue';
import {
  AlertCircle,
  Check,
  Copy,
  FileCode2,
  Loader2,
  Lock,
  RefreshCw,
} from 'lucide-vue-next';
import { useSiteStore } from '@/stores/site';
import FileTreeNodeItem from './FileTreeNodeItem.vue';

const siteStore = useSiteStore();
const copied = ref(false);
const codeScrollRef = ref<HTMLElement | null>(null);

const codeLines = computed<string[]>(() => {
  const content = siteStore.selectedFileContent;
  if (content == null || content.length === 0) return [''];
  return content.split('\n');
});

const lineCount = computed(() => {
  const content = siteStore.selectedFileContent;
  if (content == null || content.length === 0) return 0;
  return codeLines.value.length;
});

const fileExtensionBadge = computed(() => {
  const path = siteStore.selectedFilePath;
  if (!path) return null;
  const dotIdx = path.lastIndexOf('.');
  if (dotIdx < 0) return 'FILE';
  return path.slice(dotIdx + 1).toUpperCase();
});

async function copyCode(): Promise<void> {
  const content = siteStore.selectedFileContent;
  if (content == null) return;
  try {
    await navigator.clipboard?.writeText(content);
    copied.value = true;
    setTimeout(() => {
      copied.value = false;
    }, 1500);
  } catch {
    // Ignore clipboard permission errors in non-HTTPS environments
  }
}

async function scrollHighlightedLineIntoView(): Promise<void> {
  if (siteStore.highlightedLine == null) return;
  await nextTick();
  const target = codeScrollRef.value?.querySelector<HTMLElement>('[data-highlighted="true"]');
  if (target && typeof target.scrollIntoView === 'function') {
    target.scrollIntoView({ block: 'center', behavior: 'smooth' });
  }
}

watch(
  () => [
    siteStore.highlightedLine,
    siteStore.selectedFilePath,
    siteStore.selectedFileContent,
  ],
  () => {
    void scrollHighlightedLineIntoView();
  },
  { immediate: true },
);
</script>

<template>
  <div data-testid="code-viewer" class="flex h-full min-h-0 flex-1 overflow-hidden wa-surface">
    <!-- Left File Tree -->
    <div class="flex w-60 shrink-0 flex-col border-r wa-subtle">
      <div
        class="flex items-center justify-between border-b px-3 py-2"
        style="border-color: var(--wa-border)"
      >
        <span class="text-xs font-semibold" style="color: var(--wa-text-primary)">
          源码文件
          <span
            v-if="siteStore.activePreviewVersion != null"
            class="ml-1 font-mono font-normal"
            style="color: var(--wa-text-muted)"
          >
            (v{{ siteStore.activePreviewVersion }})
          </span>
        </span>
        <button
          type="button"
          aria-label="刷新文件树"
          class="inline-flex min-h-6 min-w-6 items-center justify-center rounded-md p-1 transition hover:opacity-80"
          style="color: var(--wa-text-muted)"
          @click="siteStore.ensureCodeLoaded(true)"
        >
          <RefreshCw class="h-3.5 w-3.5" aria-hidden="true" />
        </button>
      </div>

      <div
        role="tree"
        aria-label="站点源码目录树"
        class="flex-1 overflow-y-auto p-1.5"
      >
        <div
          v-if="siteStore.loadingFiles"
          class="flex items-center gap-2 px-2 py-4 text-xs"
          style="color: var(--wa-text-muted)"
        >
          <Loader2 class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
          <span>加载目录…</span>
        </div>

        <div
          v-else-if="siteStore.filesError"
          role="alert"
          class="space-y-2 p-2 text-xs text-red-500"
        >
          <div class="flex items-start gap-1.5">
            <AlertCircle class="mt-0.5 h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span>{{ siteStore.filesError }}</span>
          </div>
          <button
            type="button"
            class="rounded-lg border border-red-500/30 px-2.5 py-1 font-medium hover:bg-red-500/10 wa-surface"
            @click="siteStore.ensureCodeLoaded(true)"
          >
            重试
          </button>
        </div>

        <div
          v-else-if="siteStore.currentFileTree.length === 0"
          class="px-2 py-6 text-center text-xs"
          style="color: var(--wa-text-muted)"
        >
          暂无源码文件
        </div>

        <template v-else>
          <FileTreeNodeItem
            v-for="node in siteStore.currentFileTree"
            :key="node.path"
            :node="node"
            :selected-path="siteStore.selectedFilePath"
            @select-file="siteStore.selectFile($event)"
          />
        </template>
      </div>
    </div>

    <!-- Right Read-Only Code Panel -->
    <div class="flex min-w-0 flex-1 flex-col wa-surface">
      <div
        class="flex items-center justify-between border-b px-4 py-2"
        style="border-color: var(--wa-border)"
      >
        <div class="flex min-w-0 items-center gap-2">
          <FileCode2 class="h-4 w-4 shrink-0 text-indigo-500" aria-hidden="true" />
          <span
            class="truncate font-mono text-xs font-medium"
            style="color: var(--wa-text-primary)"
          >
            {{ siteStore.selectedFilePath || '请选择左侧文件' }}
          </span>
          <span
            v-if="siteStore.highlightedLine != null"
            data-testid="code-highlighted-line-badge"
            class="rounded px-1.5 py-0.5 font-mono text-[10px] font-semibold"
            style="background-color: var(--wa-brand-soft); color: var(--wa-brand-text)"
          >
            L{{ siteStore.highlightedLine }}
          </span>
          <span
            v-if="fileExtensionBadge"
            class="rounded px-1.5 py-0.5 font-mono text-[10px] font-semibold wa-subtle"
            style="color: var(--wa-indigo-text)"
          >
            {{ fileExtensionBadge }}
          </span>
          <span
            v-if="lineCount > 0"
            class="hidden font-mono text-[10px] sm:inline"
            style="color: var(--wa-text-muted)"
          >
            {{ lineCount }} 行
          </span>
          <span
            v-if="siteStore.selectedFilePath"
            class="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[10px] font-medium wa-subtle"
            style="color: var(--wa-text-muted)"
          >
            <Lock class="h-2.5 w-2.5" aria-hidden="true" />
            <span>只读</span>
          </span>
        </div>

        <button
          v-if="siteStore.selectedFileContent != null"
          type="button"
          class="inline-flex min-h-7 items-center gap-1 rounded-lg border px-2.5 py-1 text-xs font-medium transition hover:shadow-2xs wa-surface"
          style="color: var(--wa-text-primary)"
          @click="copyCode"
        >
          <Check v-if="copied" class="h-3.5 w-3.5 text-emerald-500" aria-hidden="true" />
          <Copy v-else class="h-3.5 w-3.5" aria-hidden="true" />
          <span>{{ copied ? '已复制' : '复制' }}</span>
        </button>
      </div>

      <div ref="codeScrollRef" class="flex-1 overflow-auto wa-code-surface">
        <div
          v-if="siteStore.loadingFileContent"
          class="flex items-center gap-2 p-4 text-xs text-slate-400"
        >
          <Loader2 class="h-4 w-4 animate-spin" aria-hidden="true" />
          <span>读取文件中…</span>
        </div>

        <div
          v-else-if="siteStore.fileContentError"
          role="alert"
          class="space-y-2 p-4 text-xs text-red-400"
        >
          <p>{{ siteStore.fileContentError }}</p>
          <button
            v-if="siteStore.selectedFilePath"
            type="button"
            class="rounded-lg border border-red-400/40 px-2.5 py-1 text-red-200 hover:bg-red-950"
            @click="siteStore.selectFile(siteStore.selectedFilePath, true)"
          >
            重试读取
          </button>
        </div>

        <div
          v-else-if="!siteStore.selectedFilePath"
          class="flex h-full items-center justify-center p-4 text-xs text-slate-500"
        >
          在左侧文件树中选择任意文件即可查看源码（无需唤醒构建容器）
        </div>

        <!-- Line-numbered code grid: gutter uses aria-hidden div so <pre><code> text stays pure -->
        <div v-else class="flex min-h-full min-w-fit py-3.5 text-xs leading-6">
          <div
            aria-hidden="true"
            class="shrink-0 border-r border-slate-800/80 text-right font-mono text-[11px] leading-6 text-slate-500 select-none"
          >
            <div
              v-for="n in Math.max(1, lineCount)"
              :key="n"
              class="px-3"
              :class="
                siteStore.highlightedLine === n
                  ? 'bg-blue-500/20 font-semibold text-blue-300'
                  : ''
              "
            >
              {{ n }}
            </div>
          </div>
          <pre
            data-testid="code-content"
            class="min-w-0 flex-1 font-mono text-xs leading-6 whitespace-pre text-slate-100"
          ><code><span
            v-for="(lineText, idx) in codeLines"
            :key="idx"
            :data-line-number="idx + 1"
            :data-highlighted="siteStore.highlightedLine === idx + 1 ? 'true' : undefined"
            class="block min-h-6 px-4"
            :class="
              siteStore.highlightedLine === idx + 1
                ? 'border-l-2 border-blue-400 bg-blue-500/18 pl-[14px]'
                : ''
            "
          >{{ lineText }}{{ idx < codeLines.length - 1 ? '\n' : '' }}</span></code></pre>
        </div>
      </div>
    </div>
  </div>
</template>
