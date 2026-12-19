<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import {
  Check,
  Code2,
  Copy,
  Download,
  FileCode,
  FileSpreadsheet,
  FileText,
  Globe,
  Image as ImageIcon,
  Loader2,
  PanelRightClose,
  RefreshCw,
} from 'lucide-vue-next';
import { downloadArtifactFile, fetchArtifactRawBlob } from '@/api/artifact';
import { useFileArtifactStore } from '@/stores/fileArtifact';
import type { WorkspaceFileArtifact } from '@/types/conversation';
import { copyTextToClipboard } from '@/utils/clipboard';
import MarkdownContent from './MarkdownContent.vue';

const MAX_TABLE_ROWS = 500;

const fileArtifactStore = useFileArtifactStore();

const loading = ref(false);
const errorMsg = ref<string | null>(null);
const downloading = ref(false);
const objectUrl = ref<string | null>(null);
const textContent = ref<string>('');
const svgViewMode = ref<'preview' | 'source'>('preview');
const copied = ref(false);
let loadNonce = 0;

const activeFile = computed<WorkspaceFileArtifact | null>(() => fileArtifactStore.activeFile);

const effectiveMode = computed<string>(() => {
  const f = activeFile.value;
  if (!f) return 'download';
  if (f.previewMode) return f.previewMode.toLowerCase();
  const ext = (f.extension ?? '').toLowerCase();
  if (['png', 'jpg', 'jpeg', 'gif', 'webp'].includes(ext)) return 'image';
  if (ext === 'pdf') return 'pdf';
  if (ext === 'md' || ext === 'markdown') return 'markdown';
  if (ext === 'csv' || ext === 'tsv') return 'table';
  if (ext === 'html' || ext === 'htm') return 'html';
  if (ext === 'svg') return 'svg';
  if (['txt', 'json', 'py', 'js', 'ts', 'xml', 'yaml', 'yml', 'sql', 'sh', 'css', 'log'].includes(ext)) {
    return 'code';
  }
  return 'download';
});

function parseDelimitedText(raw: string, delimiter: string): { headers: string[]; rows: string[][]; truncated: boolean } {
  const rows: string[][] = [];
  let row: string[] = [];
  let cell = '';
  let inQuotes = false;
  let truncated = false;

  for (let i = 0; i < raw.length; i += 1) {
    const ch = raw[i];
    if (inQuotes) {
      if (ch === '"' && raw[i + 1] === '"') {
        cell += '"';
        i += 1;
      } else if (ch === '"') {
        inQuotes = false;
      } else {
        cell += ch;
      }
    } else if (ch === '"') {
      inQuotes = true;
    } else if (ch === delimiter) {
      row.push(cell);
      cell = '';
    } else if (ch === '\r' || ch === '\n') {
      if (ch === '\r' && raw[i + 1] === '\n') i += 1;
      row.push(cell);
      if (row.some((c) => c.length > 0)) {
        rows.push(row);
      }
      row = [];
      cell = '';
      if (rows.length > MAX_TABLE_ROWS + 1) {
        truncated = true;
        break;
      }
    } else {
      cell += ch;
    }
  }
  if (!truncated && (cell.length > 0 || row.length > 0)) {
    row.push(cell);
    if (row.some((c) => c.length > 0)) {
      rows.push(row);
    }
  }

  if (rows.length === 0) {
    return { headers: [], rows: [], truncated: false };
  }
  const headers = rows[0];
  const bodyRows = rows.slice(1, MAX_TABLE_ROWS + 1);
  if (rows.length - 1 > MAX_TABLE_ROWS) {
    truncated = true;
  }
  return { headers, rows: bodyRows, truncated };
}

const parsedTable = computed(() => {
  if (effectiveMode.value !== 'table' || !textContent.value) {
    return { headers: [] as string[], rows: [] as string[][], truncated: false };
  }
  const ext = (activeFile.value?.extension ?? '').toLowerCase();
  return parseDelimitedText(textContent.value, ext === 'tsv' ? '\t' : ',');
});

function revokeCurrentUrl(): void {
  if (objectUrl.value) {
    URL.revokeObjectURL(objectUrl.value);
    objectUrl.value = null;
  }
}

async function loadActiveFileContent(): Promise<void> {
  const file = activeFile.value;
  revokeCurrentUrl();
  textContent.value = '';
  errorMsg.value = null;
  svgViewMode.value = 'preview';
  copied.value = false;

  if (!file) return;
  const mode = effectiveMode.value;
  if (mode === 'download') {
    loading.value = false;
    return;
  }

  const nonce = ++loadNonce;
  loading.value = true;
  try {
    const { blob } = await fetchArtifactRawBlob(file.artifactId, file.filename);
    if (nonce !== loadNonce) return;

    if (mode === 'image' || mode === 'pdf') {
      objectUrl.value = URL.createObjectURL(blob);
    } else if (mode === 'svg') {
      const svgBlob = new Blob([blob], { type: 'image/svg+xml' });
      objectUrl.value = URL.createObjectURL(svgBlob);
      textContent.value = await blob.text();
    } else {
      textContent.value = await blob.text();
    }
  } catch (err) {
    if (nonce !== loadNonce) return;
    errorMsg.value = err instanceof Error ? err.message : '加载文件内容失败，请尝试直接下载';
  } finally {
    if (nonce === loadNonce) {
      loading.value = false;
    }
  }
}

watch(
  () => activeFile.value?.artifactId,
  () => {
    void loadActiveFileContent();
  },
  { immediate: true },
);

onBeforeUnmount(() => {
  loadNonce += 1;
  revokeCurrentUrl();
});

async function handleDownload(): Promise<void> {
  const file = activeFile.value;
  if (!file || downloading.value) return;
  downloading.value = true;
  try {
    await downloadArtifactFile(file.artifactId, file.filename);
  } catch (err) {
    errorMsg.value = err instanceof Error ? err.message : '下载文件失败';
  } finally {
    downloading.value = false;
  }
}

async function handleCopyText(): Promise<void> {
  if (!textContent.value) return;
  const ok = await copyTextToClipboard(textContent.value);
  if (ok) {
    copied.value = true;
    setTimeout(() => {
      copied.value = false;
    }, 1800);
  }
}

function formatBytes(bytes?: number | null): string {
  if (!bytes || !Number.isFinite(bytes) || bytes <= 0) return '';
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

function fileIconFor(file: WorkspaceFileArtifact) {
  const mode = (file.previewMode ?? '').toLowerCase();
  if (mode === 'image' || mode === 'svg') return ImageIcon;
  if (mode === 'table') return FileSpreadsheet;
  if (mode === 'html') return Globe;
  if (mode === 'code') return FileCode;
  return FileText;
}
</script>

<template>
  <section
    data-testid="file-artifact-canvas"
    aria-label="工作区文件产物画布"
    class="flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden wa-canvas-bg"
  >
    <!-- Header Bar -->
    <div
      class="flex shrink-0 items-center justify-between gap-2 border-b px-3.5 py-2.5 wa-elevated"
      style="border-color: var(--wa-border)"
    >
      <div class="flex min-w-0 items-center gap-2">
        <component
          :is="activeFile ? fileIconFor(activeFile) : FileText"
          class="h-4 w-4 shrink-0 text-emerald-600 dark:text-emerald-400"
          aria-hidden="true"
        />
        <div class="min-w-0">
          <h2
            class="truncate text-[13.5px] font-semibold"
            style="color: var(--wa-text-primary)"
            :title="activeFile?.sourcePath || activeFile?.filename"
          >
            {{ activeFile?.title || activeFile?.filename || '工作区文件' }}
          </h2>
          <p
            v-if="activeFile"
            class="truncate text-[11px]"
            style="color: var(--wa-text-muted)"
          >
            {{ activeFile.filename }}
            <template v-if="formatBytes(activeFile.sizeBytes)">
              · {{ formatBytes(activeFile.sizeBytes) }}
            </template>
            <template v-if="activeFile.description">
              · {{ activeFile.description }}
            </template>
          </p>
        </div>
      </div>

      <div class="flex shrink-0 items-center gap-1.5">
        <button
          v-if="effectiveMode === 'svg'"
          type="button"
          class="inline-flex min-h-7.5 items-center gap-1 rounded-lg border px-2.5 py-1 text-xs font-medium transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06] wa-surface"
          style="color: var(--wa-text-secondary)"
          @click="svgViewMode = svgViewMode === 'preview' ? 'source' : 'preview'"
        >
          <Code2 class="h-3.5 w-3.5" aria-hidden="true" />
          <span>{{ svgViewMode === 'preview' ? '查看源码' : '预览图像' }}</span>
        </button>

        <button
          v-if="textContent && (effectiveMode === 'code' || effectiveMode === 'markdown' || (effectiveMode === 'svg' && svgViewMode === 'source'))"
          type="button"
          class="inline-flex min-h-7.5 items-center gap-1 rounded-lg border px-2.5 py-1 text-xs font-medium transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06] wa-surface"
          style="color: var(--wa-text-secondary)"
          @click="handleCopyText"
        >
          <Check v-if="copied" class="h-3.5 w-3.5 text-emerald-500" aria-hidden="true" />
          <Copy v-else class="h-3.5 w-3.5" aria-hidden="true" />
          <span>{{ copied ? '已复制' : '复制' }}</span>
        </button>

        <button
          v-if="activeFile"
          type="button"
          data-testid="file-canvas-download-btn"
          :disabled="downloading"
          class="inline-flex min-h-7.5 items-center gap-1.5 rounded-lg px-3 py-1 text-xs font-medium shadow-2xs transition disabled:opacity-50"
          style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
          @click="handleDownload"
        >
          <Loader2 v-if="downloading" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
          <Download v-else class="h-3.5 w-3.5" aria-hidden="true" />
          <span>下载</span>
        </button>

        <button
          type="button"
          data-testid="file-canvas-close-btn"
          aria-label="隐藏文件画布"
          title="隐藏画布"
          class="inline-flex min-h-7.5 min-w-7.5 items-center justify-center rounded-lg p-1.5 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.06]"
          style="color: var(--wa-text-muted)"
          @click="fileArtifactStore.toggleCanvas(false)"
        >
          <PanelRightClose class="h-4 w-4" aria-hidden="true" />
        </button>
      </div>
    </div>

    <!-- Multi-file Switcher Bar -->
    <div
      v-if="fileArtifactStore.files.length > 1"
      data-testid="file-canvas-switcher"
      class="flex shrink-0 items-center gap-1.5 overflow-x-auto border-b px-3 py-2 wa-surface"
      style="border-color: var(--wa-border)"
    >
      <button
        v-for="item in fileArtifactStore.files"
        :key="item.artifactId"
        type="button"
        :data-testid="`file-tab-${item.artifactId}`"
        :aria-pressed="activeFile?.artifactId === item.artifactId"
        class="inline-flex shrink-0 items-center gap-1.5 rounded-full border px-3 py-1 text-xs font-medium transition"
        :style="
          activeFile?.artifactId === item.artifactId
            ? 'background-color: var(--wa-brand-soft); border-color: color-mix(in oklab, var(--wa-brand) 42%, transparent); color: var(--wa-brand-text)'
            : 'background-color: var(--wa-bg-elevated); border-color: var(--wa-border); color: var(--wa-text-secondary)'
        "
        @click="fileArtifactStore.selectFile(item.artifactId)"
      >
        <component :is="fileIconFor(item)" class="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
        <span class="max-w-[160px] truncate">{{ item.filename }}</span>
      </button>
    </div>

    <!-- Preview Body -->
    <div class="relative flex min-h-0 flex-1 flex-col overflow-hidden">
      <div
        v-if="loading"
        class="flex flex-1 flex-col items-center justify-center gap-2 text-xs"
        style="color: var(--wa-text-muted)"
      >
        <Loader2 class="h-5 w-5 animate-spin" style="color: var(--wa-brand)" aria-hidden="true" />
        <span>正在加载文件内容…</span>
      </div>

      <div
        v-else-if="errorMsg"
        class="flex flex-1 flex-col items-center justify-center gap-3 p-6 text-center"
      >
        <p class="max-w-md text-xs text-red-600 dark:text-red-400">{{ errorMsg }}</p>
        <div class="flex items-center gap-2">
          <button
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg border px-3 py-1.5 text-xs font-medium wa-surface"
            style="color: var(--wa-text-primary)"
            @click="loadActiveFileContent"
          >
            <RefreshCw class="h-3.5 w-3.5" aria-hidden="true" />
            <span>重试预览</span>
          </button>
          <button
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-medium"
            style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
            @click="handleDownload"
          >
            <Download class="h-3.5 w-3.5" aria-hidden="true" />
            <span>直接下载</span>
          </button>
        </div>
      </div>

      <div
        v-else-if="!activeFile"
        class="flex flex-1 items-center justify-center p-6 text-xs"
        style="color: var(--wa-text-muted)"
      >
        暂无可预览的工作区文件
      </div>

      <!-- 1. Raster Image or Safe SVG <img> -->
      <div
        v-else-if="(effectiveMode === 'image' || (effectiveMode === 'svg' && svgViewMode === 'preview')) && objectUrl"
        class="flex flex-1 items-center justify-center overflow-auto p-6"
      >
        <img
          :src="objectUrl"
          :alt="activeFile.filename"
          class="max-h-full max-w-full rounded-xl border object-contain shadow-sm"
          style="border-color: var(--wa-border)"
        />
      </div>

      <!-- 2. PDF Inline Frame -->
      <iframe
        v-else-if="effectiveMode === 'pdf' && objectUrl"
        :src="objectUrl"
        :title="activeFile.filename"
        class="h-full w-full flex-1 border-0 bg-white"
      />

      <!-- 3. Isolated HTML Preview (strict empty sandbox) -->
      <iframe
        v-else-if="effectiveMode === 'html'"
        sandbox=""
        :srcdoc="textContent"
        :title="activeFile.filename"
        data-testid="file-canvas-html-iframe"
        class="h-full w-full flex-1 border-0 bg-white"
      />

      <!-- 4. Markdown Safe Renderer -->
      <div
        v-else-if="effectiveMode === 'markdown'"
        class="flex-1 overflow-y-auto px-6 py-5"
      >
        <div class="mx-auto max-w-3xl">
          <MarkdownContent :text="textContent" />
        </div>
      </div>

      <!-- 5. Accessible Sticky-Header CSV / TSV Table -->
      <div
        v-else-if="effectiveMode === 'table'"
        class="flex min-h-0 flex-1 flex-col overflow-hidden p-4"
      >
        <div
          v-if="parsedTable.truncated"
          class="mb-2 shrink-0 rounded-xl bg-amber-500/10 px-3 py-1.5 text-xs text-amber-700 dark:text-amber-300"
        >
          仅展示前 {{ MAX_TABLE_ROWS }} 行预览，完整数据请点击右上角「下载」查看。
        </div>
        <div
          tabindex="0"
          role="region"
          :aria-label="`${activeFile.filename} 数据表格预览`"
          class="min-h-0 flex-1 overflow-auto rounded-xl border wa-elevated"
          style="border-color: var(--wa-border)"
        >
          <table class="w-full border-separate border-spacing-0 text-left text-xs">
            <caption class="visually-hidden">{{ activeFile.filename }}</caption>
            <thead class="sticky top-0 z-10 wa-subtle">
              <tr>
                <th
                  v-for="(h, hIdx) in parsedTable.headers"
                  :key="hIdx"
                  scope="col"
                  class="whitespace-nowrap border-b px-3 py-2 font-semibold"
                  style="border-color: var(--wa-border); color: var(--wa-text-primary)"
                >
                  {{ h }}
                </th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="(r, rIdx) in parsedTable.rows"
                :key="rIdx"
                class="transition hover:bg-black/[0.02] dark:hover:bg-white/[0.03]"
              >
                <td
                  v-for="(cell, cIdx) in r"
                  :key="cIdx"
                  class="max-w-[260px] truncate whitespace-nowrap border-b px-3 py-2"
                  style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
                  :title="cell"
                >
                  {{ cell }}
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <!-- 6. Code / Plain Text / JSON / SVG Source -->
      <div
        v-else-if="effectiveMode === 'code' || (effectiveMode === 'svg' && svgViewMode === 'source')"
        class="flex-1 overflow-auto p-4"
      >
        <pre
          class="min-h-full rounded-xl border p-4 font-mono text-xs leading-relaxed whitespace-pre-wrap break-words wa-elevated"
          style="border-color: var(--wa-border); color: var(--wa-text-primary)"
        ><code>{{ textContent }}</code></pre>
      </div>

      <!-- 7. Binary / Office / Archive Download Fallback Card -->
      <div
        v-else
        class="flex flex-1 flex-col items-center justify-center p-6 text-center"
      >
        <div
          class="w-full max-w-sm space-y-4 rounded-2xl border p-6 shadow-xs wa-elevated"
          style="border-color: var(--wa-border)"
        >
          <div
            class="mx-auto flex h-12 w-12 items-center justify-center rounded-2xl wa-subtle"
            style="color: var(--wa-brand)"
          >
            <component :is="fileIconFor(activeFile)" class="h-6 w-6" aria-hidden="true" />
          </div>
          <div class="space-y-1">
            <p class="truncate text-sm font-semibold" style="color: var(--wa-text-primary)">
              {{ activeFile.filename }}
            </p>
            <p class="text-xs" style="color: var(--wa-text-muted)">
              {{ activeFile.contentType || '二进制文件' }}
              <template v-if="formatBytes(activeFile.sizeBytes)">
                · {{ formatBytes(activeFile.sizeBytes) }}
              </template>
            </p>
            <p
              v-if="activeFile.description"
              class="pt-1 text-xs leading-relaxed"
              style="color: var(--wa-text-secondary)"
            >
              {{ activeFile.description }}
            </p>
          </div>
          <button
            type="button"
            :disabled="downloading"
            class="inline-flex min-h-9 w-full items-center justify-center gap-2 rounded-xl px-4 py-2 text-xs font-semibold shadow-xs transition disabled:opacity-50"
            style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
            @click="handleDownload"
          >
            <Loader2 v-if="downloading" class="h-4 w-4 animate-spin" aria-hidden="true" />
            <Download v-else class="h-4 w-4" aria-hidden="true" />
            <span>下载此文件到本地打开</span>
          </button>
        </div>
      </div>
    </div>
  </section>
</template>
