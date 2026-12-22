<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, ref, watch } from 'vue';
import {
  Check,
  Code2,
  Copy,
  Download,
  Eye,
  FileCode,
  FileSpreadsheet,
  FileText,
  Globe,
  Image as ImageIcon,
  Loader2,
  Maximize2,
  Minimize2,
  PanelLeft,
  PanelRightClose,
  Presentation,
  RefreshCw,
  RotateCcw,
  Search,
  X,
  ZoomIn,
  ZoomOut,
} from 'lucide-vue-next';
import { downloadArtifactFile, fetchArtifactRawBlob } from '@/api/artifact';
import { useCanvasShell } from '@/composables/useCanvasShell';
import { useFileArtifactStore } from '@/stores/fileArtifact';
import type { WorkspaceFileArtifact } from '@/types/conversation';
import { copyTextToClipboard } from '@/utils/clipboard';
import {
  type CodeToken,
  highlightCodeToLines,
  plainCodeLines,
} from '@/utils/codeHighlight';
import {
  type FilePreviewMode,
  formatFileBytes,
  getFileKindLabel,
  resolveEffectivePreviewMode,
} from '@/utils/filePreview';
import MarkdownContent from './MarkdownContent.vue';

const DocxPreview = defineAsyncComponent(() => import('./preview/DocxPreview.vue'));
const ExcelPreview = defineAsyncComponent(() => import('./preview/ExcelPreview.vue'));
const PptxPreview = defineAsyncComponent(() => import('./preview/PptxPreview.vue'));

const MAX_TABLE_ROWS = 500;

const fileArtifactStore = useFileArtifactStore();
const { isCanvasFullscreen, toggleCanvasFullscreen, setCanvasFullscreen } = useCanvasShell();

const loading = ref(false);
const errorMsg = ref<string | null>(null);
const downloading = ref(false);
const rawBlob = ref<Blob | null>(null);
const objectUrl = ref<string | null>(null);
const textContent = ref<string>('');
const highlightedCodeLines = ref<CodeToken[][] | null>(null);
const sourceToggle = ref<'preview' | 'source'>('preview');
const showFileDrawer = ref(true);
const imageZoom = ref(100);
const tableSearch = ref('');
const copied = ref(false);
const statusAnnouncement = ref('');

let loadNonce = 0;
let highlightNonce = 0;

const activeFile = computed<WorkspaceFileArtifact | null>(() => fileArtifactStore.activeFile);

const effectiveMode = computed<FilePreviewMode>(() => {
  const f = activeFile.value;
  if (!f) return 'download';
  return resolveEffectivePreviewMode(f.previewMode, f.extension, f.filename);
});

const fileKindBadge = computed(() =>
  activeFile.value ? getFileKindLabel(effectiveMode.value, activeFile.value.extension) : '',
);

const canToggleSource = computed(
  () => effectiveMode.value === 'svg' || effectiveMode.value === 'markdown',
);

const isCodeViewActive = computed(
  () =>
    effectiveMode.value === 'code' ||
    (canToggleSource.value && sourceToggle.value === 'source'),
);

const rawCodeLines = computed<string[]>(() =>
  textContent.value ? textContent.value.split('\n') : [''],
);

const renderedCodeLines = computed<CodeToken[][]>(() => {
  if (
    highlightedCodeLines.value &&
    highlightedCodeLines.value.length === rawCodeLines.value.length
  ) {
    return highlightedCodeLines.value;
  }
  return plainCodeLines(textContent.value);
});

watch(
  () => [isCodeViewActive.value, textContent.value, activeFile.value?.filename] as const,
  async ([active, text, filename]) => {
    const nonce = ++highlightNonce;
    highlightedCodeLines.value = null;
    if (!active || !text) return;
    const tokens = await highlightCodeToLines(text, filename);
    if (nonce === highlightNonce) {
      highlightedCodeLines.value = tokens;
    }
  },
  { immediate: true },
);

function parseDelimitedText(
  raw: string,
  delimiter: string,
): { headers: string[]; rows: string[][]; truncated: boolean } {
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

const filteredTableRows = computed(() => {
  const q = tableSearch.value.trim().toLowerCase();
  if (!q) return parsedTable.value.rows;
  return parsedTable.value.rows.filter((r) => r.some((cell) => cell.toLowerCase().includes(q)));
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
  rawBlob.value = null;
  textContent.value = '';
  highlightedCodeLines.value = null;
  errorMsg.value = null;
  sourceToggle.value = 'preview';
  imageZoom.value = 100;
  tableSearch.value = '';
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

    rawBlob.value = blob;

    if (mode === 'docx' || mode === 'excel' || mode === 'pptx') {
      // 由对应懒加载 Office 预览子组件消费 rawBlob
      return;
    }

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
  highlightNonce += 1;
  revokeCurrentUrl();
});

async function handleDownload(): Promise<void> {
  const file = activeFile.value;
  if (!file || downloading.value) return;
  downloading.value = true;
  try {
    await downloadArtifactFile(file.artifactId, file.filename);
    statusAnnouncement.value = `已开始下载 ${file.filename}`;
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
    statusAnnouncement.value = '文件内容已复制';
    setTimeout(() => {
      copied.value = false;
    }, 1800);
  }
}

function handleCloseCanvas(): void {
  setCanvasFullscreen(false);
  fileArtifactStore.toggleCanvas(false);
}

function fileIconFor(file: WorkspaceFileArtifact) {
  const mode = resolveEffectivePreviewMode(file.previewMode, file.extension, file.filename);
  if (mode === 'image' || mode === 'svg') return ImageIcon;
  if (mode === 'excel' || mode === 'table') return FileSpreadsheet;
  if (mode === 'pptx') return Presentation;
  if (mode === 'html') return Globe;
  if (mode === 'code') return FileCode;
  return FileText;
}

function fileAccentClassFor(file: WorkspaceFileArtifact): string {
  const mode = resolveEffectivePreviewMode(file.previewMode, file.extension, file.filename);
  switch (mode) {
    case 'docx':
      return 'text-blue-600 dark:text-blue-400';
    case 'excel':
    case 'table':
      return 'text-emerald-600 dark:text-emerald-400';
    case 'pptx':
      return 'text-orange-600 dark:text-orange-400';
    case 'pdf':
      return 'text-rose-600 dark:text-rose-400';
    case 'image':
    case 'svg':
      return 'text-violet-600 dark:text-violet-400';
    case 'code':
    case 'html':
      return 'text-sky-600 dark:text-sky-400';
    default:
      return 'text-slate-600 dark:text-slate-400';
  }
}
</script>

<template>
  <section
    data-testid="file-artifact-canvas"
    aria-label="工作区文件产物画布"
    class="flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden wa-surface"
  >
    <!-- Single-Row Unified Workspace File Header -->
    <header
      role="toolbar"
      aria-label="文件画布工具栏"
      class="flex min-h-11 shrink-0 items-center justify-between gap-2 border-b px-3 py-1.5 wa-glass-header"
    >
      <div class="flex min-w-0 items-center gap-2">
        <button
          v-if="fileArtifactStore.files.length > 1"
          type="button"
          :aria-pressed="showFileDrawer"
          :aria-label="showFileDrawer ? '收起文件列表' : '展开文件列表'"
          title="切换工作区文件列表"
          class="inline-flex min-h-7 items-center gap-1 rounded-lg border px-2 py-1 text-xs font-medium transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06] wa-surface"
          style="color: var(--wa-text-secondary)"
          @click="showFileDrawer = !showFileDrawer"
        >
          <PanelLeft class="h-3.5 w-3.5" aria-hidden="true" />
          <span class="font-mono text-[11px]">{{ fileArtifactStore.files.length }}</span>
        </button>

        <component
          :is="activeFile ? fileIconFor(activeFile) : FileText"
          class="h-4 w-4 shrink-0"
          :class="activeFile ? fileAccentClassFor(activeFile) : 'text-slate-500'"
          aria-hidden="true"
        />

        <div class="flex min-w-0 items-center gap-2">
          <h2
            class="truncate text-[13px] font-semibold tracking-tight"
            style="color: var(--wa-text-primary)"
            :title="activeFile?.sourcePath || activeFile?.filename"
          >
            {{ activeFile?.title || activeFile?.filename || '工作区文件' }}
          </h2>
          <span
            v-if="fileKindBadge"
            class="hidden shrink-0 rounded-md px-1.5 py-0.5 font-mono text-[10px] font-semibold sm:inline wa-subtle"
            style="color: var(--wa-text-secondary)"
          >
            {{ fileKindBadge }}
          </span>
          <span
            v-if="activeFile && formatFileBytes(activeFile.sizeBytes)"
            class="wa-cq-md-show shrink-0 font-mono text-[11px]"
            style="color: var(--wa-text-muted)"
          >
            {{ formatFileBytes(activeFile.sizeBytes) }}
          </span>
        </div>
      </div>

      <div class="flex shrink-0 items-center gap-1.5">
        <!-- Preview / Source Toggle for SVG and Markdown -->
        <div
          v-if="canToggleSource && textContent"
          role="group"
          aria-label="文档视图模式"
          class="inline-flex items-center gap-0.5 rounded-lg border p-0.5 wa-subtle"
          style="border-color: var(--wa-border)"
        >
          <button
            type="button"
            :aria-pressed="sourceToggle === 'preview'"
            class="inline-flex min-h-6 items-center gap-1 rounded-md px-2 py-0.5 text-[11px] font-medium transition"
            :class="sourceToggle === 'preview' ? 'wa-elevated shadow-2xs' : 'opacity-70 hover:opacity-100'"
            :style="sourceToggle === 'preview' ? 'color: var(--wa-text-primary)' : 'color: var(--wa-text-secondary)'"
            @click="sourceToggle = 'preview'"
          >
            <Eye class="h-3 w-3" aria-hidden="true" />
            <span>预览</span>
          </button>
          <button
            type="button"
            :aria-pressed="sourceToggle === 'source'"
            class="inline-flex min-h-6 items-center gap-1 rounded-md px-2 py-0.5 text-[11px] font-medium transition"
            :class="sourceToggle === 'source' ? 'wa-elevated shadow-2xs' : 'opacity-70 hover:opacity-100'"
            :style="sourceToggle === 'source' ? 'color: var(--wa-text-primary)' : 'color: var(--wa-text-secondary)'"
            @click="sourceToggle = 'source'"
          >
            <Code2 class="h-3 w-3" aria-hidden="true" />
            <span>源码</span>
          </button>
        </div>

        <button
          v-if="textContent && (isCodeViewActive || effectiveMode === 'markdown')"
          type="button"
          class="inline-flex min-h-7 items-center gap-1 rounded-lg border px-2 py-1 text-xs font-medium transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06] wa-surface"
          style="color: var(--wa-text-secondary)"
          @click="handleCopyText"
        >
          <Check v-if="copied" class="h-3.5 w-3.5 text-emerald-500" aria-hidden="true" />
          <Copy v-else class="h-3.5 w-3.5" aria-hidden="true" />
          <span class="wa-cq-md-show">{{ copied ? '已复制' : '复制' }}</span>
        </button>

        <button
          v-if="activeFile"
          type="button"
          data-testid="file-canvas-download-btn"
          :disabled="downloading"
          class="inline-flex min-h-7 items-center gap-1 rounded-lg px-2.5 py-1 text-xs font-semibold shadow-2xs transition disabled:opacity-50"
          style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
          @click="handleDownload"
        >
          <Loader2 v-if="downloading" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
          <Download v-else class="h-3.5 w-3.5" aria-hidden="true" />
          <span>下载</span>
        </button>

        <button
          type="button"
          data-testid="file-canvas-fullscreen-btn"
          :aria-pressed="isCanvasFullscreen"
          :aria-label="isCanvasFullscreen ? '退出画布全屏' : '展开画布全屏'"
          :title="isCanvasFullscreen ? '退出全屏' : '展开全屏'"
          class="inline-flex min-h-7 min-w-7 items-center justify-center rounded-lg p-1.5 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.08]"
          style="color: var(--wa-text-muted)"
          @click="toggleCanvasFullscreen"
        >
          <Minimize2 v-if="isCanvasFullscreen" class="h-3.5 w-3.5" aria-hidden="true" />
          <Maximize2 v-else class="h-3.5 w-3.5" aria-hidden="true" />
        </button>

        <button
          type="button"
          data-testid="file-canvas-close-btn"
          aria-label="隐藏文件画布"
          title="隐藏画布"
          class="inline-flex min-h-7 min-w-7 items-center justify-center rounded-lg p-1.5 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.08]"
          style="color: var(--wa-text-muted)"
          @click="handleCloseCanvas"
        >
          <PanelRightClose class="h-4 w-4" aria-hidden="true" />
        </button>
      </div>
    </header>

    <p role="status" class="visually-hidden">{{ statusAnnouncement }}</p>

    <!-- Main Split: Collapsible Kimi/Manus-Style Multi-File Sidebar + Preview Stage -->
    <div class="flex min-h-0 flex-1 overflow-hidden">
      <aside
        v-if="fileArtifactStore.files.length > 1 && showFileDrawer"
        data-testid="file-canvas-switcher"
        aria-label="工作区文件列表"
        class="flex w-48 shrink-0 flex-col border-r wa-sidebar-bg"
        style="border-color: var(--wa-border)"
      >
        <div
          class="flex h-8 shrink-0 items-center justify-between border-b px-3 text-[11px] font-semibold"
          style="border-color: var(--wa-border); color: var(--wa-text-muted)"
        >
          <span>工作区产物</span>
          <span class="font-mono">{{ fileArtifactStore.files.length }}</span>
        </div>
        <div class="flex-1 space-y-0.5 overflow-y-auto p-1.5">
          <button
            v-for="item in fileArtifactStore.files"
            :key="item.artifactId"
            type="button"
            :data-testid="`file-tab-${item.artifactId}`"
            :aria-pressed="activeFile?.artifactId === item.artifactId"
            class="flex w-full items-center gap-2 rounded-lg px-2 py-1.5 text-left text-xs transition"
            :class="
              activeFile?.artifactId === item.artifactId
                ? 'font-semibold shadow-2xs'
                : 'hover:bg-black/[0.04] dark:hover:bg-white/[0.05]'
            "
            :style="
              activeFile?.artifactId === item.artifactId
                ? 'background-color: var(--wa-brand-soft); color: var(--wa-brand-text)'
                : 'color: var(--wa-text-secondary)'
            "
            :title="item.sourcePath || item.filename"
            @click="fileArtifactStore.selectFile(item.artifactId)"
          >
            <component
              :is="fileIconFor(item)"
              class="h-3.5 w-3.5 shrink-0"
              :class="activeFile?.artifactId === item.artifactId ? '' : fileAccentClassFor(item)"
              aria-hidden="true"
            />
            <div class="min-w-0 flex-1">
              <div class="truncate text-[11.5px]">{{ item.filename }}</div>
              <div
                v-if="formatFileBytes(item.sizeBytes)"
                class="truncate font-mono text-[10px] opacity-65"
              >
                {{ formatFileBytes(item.sizeBytes) }}
              </div>
            </div>
          </button>
        </div>
      </aside>

      <!-- Preview Stage Body -->
      <div class="relative flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden">
        <div
          v-if="loading"
          class="flex flex-1 flex-col items-center justify-center gap-2 text-xs wa-reading-stage"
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

        <!-- 1. Word (.docx) Client-Side Preview -->
        <DocxPreview
          v-else-if="effectiveMode === 'docx' && rawBlob"
          :blob="rawBlob"
          :filename="activeFile.filename"
        />

        <!-- 2. Excel (.xlsx / .xls) Multi-Sheet Preview (Route A) -->
        <ExcelPreview
          v-else-if="effectiveMode === 'excel' && rawBlob"
          :blob="rawBlob"
          :filename="activeFile.filename"
        />

        <!-- 3. PowerPoint (.pptx) Client-Side Preview -->
        <PptxPreview
          v-else-if="effectiveMode === 'pptx' && rawBlob"
          :blob="rawBlob"
          :filename="activeFile.filename"
        />

        <!-- 4. Raster Image or Safe SVG <img> with Checkerboard & Zoom Bar -->
        <div
          v-else-if="(effectiveMode === 'image' || (effectiveMode === 'svg' && sourceToggle === 'preview')) && objectUrl"
          class="relative flex min-h-0 flex-1 flex-col overflow-hidden wa-checkerboard"
        >
          <div class="flex flex-1 items-center justify-center overflow-auto p-6">
            <img
              :src="objectUrl"
              :alt="activeFile.filename"
              class="rounded-xl border bg-white/80 object-contain shadow-md transition-transform duration-150 dark:bg-slate-900/50"
              :style="{
                borderColor: 'var(--wa-border)',
                maxHeight: imageZoom === 100 ? '100%' : 'none',
                maxWidth: imageZoom === 100 ? '100%' : 'none',
                transform: imageZoom === 100 ? undefined : `scale(${imageZoom / 100})`,
              }"
            />
          </div>
          <div
            role="toolbar"
            aria-label="图片缩放控制"
            class="absolute bottom-3 left-1/2 flex -translate-x-1/2 items-center gap-1 rounded-full border px-2 py-1 shadow-lg wa-elevated"
            style="border-color: var(--wa-border-strong)"
          >
            <button
              type="button"
              aria-label="缩小图片"
              :disabled="imageZoom <= 50"
              class="inline-flex min-h-6 min-w-6 items-center justify-center rounded-full p-1 transition hover:bg-black/[0.06] disabled:opacity-35 dark:hover:bg-white/[0.08]"
              style="color: var(--wa-text-secondary)"
              @click="imageZoom = Math.max(50, imageZoom - 25)"
            >
              <ZoomOut class="h-3.5 w-3.5" aria-hidden="true" />
            </button>
            <span
              class="min-w-[42px] text-center font-mono text-[11px] font-medium tabular-nums"
              style="color: var(--wa-text-primary)"
            >
              {{ imageZoom }}%
            </span>
            <button
              type="button"
              aria-label="放大图片"
              :disabled="imageZoom >= 250"
              class="inline-flex min-h-6 min-w-6 items-center justify-center rounded-full p-1 transition hover:bg-black/[0.06] disabled:opacity-35 dark:hover:bg-white/[0.08]"
              style="color: var(--wa-text-secondary)"
              @click="imageZoom = Math.min(250, imageZoom + 25)"
            >
              <ZoomIn class="h-3.5 w-3.5" aria-hidden="true" />
            </button>
            <button
              v-if="imageZoom !== 100"
              type="button"
              aria-label="重置缩放"
              class="inline-flex min-h-6 min-w-6 items-center justify-center rounded-full p-1 transition hover:bg-black/[0.06] dark:hover:bg-white/[0.08]"
              style="color: var(--wa-text-muted)"
              @click="imageZoom = 100"
            >
              <RotateCcw class="h-3 w-3" aria-hidden="true" />
            </button>
          </div>
        </div>

        <!-- 5. PDF Inline Frame -->
        <div
          v-else-if="effectiveMode === 'pdf' && objectUrl"
          class="flex min-h-0 flex-1 flex-col p-2 wa-reading-stage"
        >
          <iframe
            :src="objectUrl"
            :title="activeFile.filename"
            class="h-full w-full flex-1 rounded-xl border bg-white shadow-sm"
            style="border-color: var(--wa-border)"
          />
        </div>

        <!-- 6. Isolated HTML Preview (strict empty sandbox) -->
        <iframe
          v-else-if="effectiveMode === 'html'"
          sandbox=""
          :srcdoc="textContent"
          :title="activeFile.filename"
          data-testid="file-canvas-html-iframe"
          class="h-full w-full flex-1 border-0 bg-white"
        />

        <!-- 7. Markdown Paper Reading Stage -->
        <div
          v-else-if="effectiveMode === 'markdown' && sourceToggle === 'preview'"
          class="flex-1 overflow-y-auto px-4 py-5 wa-reading-stage sm:px-6"
        >
          <article
            class="mx-auto max-w-3xl rounded-2xl border px-6 py-6 shadow-xs sm:px-8 wa-elevated"
            style="border-color: var(--wa-border)"
          >
            <MarkdownContent :text="textContent" />
          </article>
        </div>

        <!-- 8. Accessible Sticky-Header CSV / TSV Table with Search -->
        <div
          v-else-if="effectiveMode === 'table'"
          class="flex min-h-0 flex-1 flex-col overflow-hidden"
        >
          <div
            class="flex shrink-0 items-center justify-between gap-2 border-b px-3.5 py-1.5 wa-surface"
            style="border-color: var(--wa-border)"
          >
            <div
              class="flex items-center gap-1.5 rounded-lg border px-2 py-1 wa-subtle"
              style="border-color: var(--wa-border)"
            >
              <Search class="h-3.5 w-3.5 shrink-0" style="color: var(--wa-text-muted)" aria-hidden="true" />
              <input
                v-model="tableSearch"
                type="search"
                placeholder="筛选表格内容…"
                aria-label="筛选表格行"
                class="w-40 bg-transparent text-xs outline-none"
                style="color: var(--wa-text-primary)"
              />
              <button
                v-if="tableSearch"
                type="button"
                aria-label="清除筛选"
                class="rounded p-0.5 hover:bg-black/[0.06] dark:hover:bg-white/[0.08]"
                style="color: var(--wa-text-muted)"
                @click="tableSearch = ''"
              >
                <X class="h-3 w-3" aria-hidden="true" />
              </button>
            </div>
            <span class="font-mono text-[11px] tabular-nums" style="color: var(--wa-text-muted)">
              {{ filteredTableRows.length }} 行 · {{ parsedTable.headers.length }} 列
            </span>
          </div>

          <div
            v-if="parsedTable.truncated"
            class="shrink-0 border-b bg-amber-500/10 px-3.5 py-1.5 text-[11px] text-amber-700 dark:text-amber-300"
            style="border-color: var(--wa-border)"
          >
            仅展示前 {{ MAX_TABLE_ROWS }} 行预览，完整数据请点击右上角「下载」查看。
          </div>

          <div
            tabindex="0"
            role="region"
            :aria-label="`${activeFile.filename} 数据表格预览`"
            class="min-h-0 flex-1 overflow-auto wa-canvas-bg"
          >
            <table class="w-full border-separate border-spacing-0 text-left text-xs">
              <caption class="visually-hidden">{{ activeFile.filename }}</caption>
              <thead class="sticky top-0 z-20 wa-subtle">
                <tr>
                  <th
                    scope="col"
                    class="sticky left-0 z-30 w-10 border-b border-r px-2 py-2 text-center font-mono text-[10.5px] font-medium wa-subtle"
                    style="border-color: var(--wa-border); color: var(--wa-text-muted)"
                  >
                    #
                  </th>
                  <th
                    v-for="(h, hIdx) in parsedTable.headers"
                    :key="hIdx"
                    scope="col"
                    class="whitespace-nowrap border-b border-r px-3 py-2 font-semibold wa-subtle"
                    style="border-color: var(--wa-border); color: var(--wa-text-primary)"
                  >
                    {{ h }}
                  </th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="(r, rIdx) in filteredTableRows"
                  :key="rIdx"
                  class="transition hover:bg-black/[0.025] dark:hover:bg-white/[0.03]"
                >
                  <th
                    scope="row"
                    class="sticky left-0 z-10 border-b border-r px-2 py-1.5 text-center font-mono text-[10.5px] font-normal tabular-nums wa-surface"
                    style="border-color: var(--wa-border); color: var(--wa-text-muted)"
                  >
                    {{ rIdx + 1 }}
                  </th>
                  <td
                    v-for="(cell, cIdx) in r"
                    :key="cIdx"
                    class="max-w-[260px] truncate whitespace-nowrap border-b border-r px-3 py-1.5"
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

        <!-- 9. Syntax-Highlighted Dark Code Viewer (Code / JSON / SVG Source / Markdown Source) -->
        <div
          v-else-if="isCodeViewActive"
          class="flex-1 overflow-auto wa-code-surface"
        >
          <div class="flex min-h-full min-w-fit py-3.5 text-xs leading-6">
            <div
              aria-hidden="true"
              class="shrink-0 border-r border-slate-800/80 text-right font-mono text-[11px] leading-6 text-slate-500 select-none"
            >
              <div
                v-for="n in Math.max(1, rawCodeLines.length)"
                :key="n"
                class="px-3 tabular-nums"
              >
                {{ n }}
              </div>
            </div>
            <pre class="min-w-0 flex-1 font-mono text-xs leading-6 whitespace-pre text-slate-100"><code><span
              v-for="(tokens, idx) in renderedCodeLines"
              :key="idx"
              class="block min-h-6 px-4"
            ><template v-for="(tok, tIdx) in tokens" :key="tIdx"><span v-if="tok.className" :class="tok.className">{{ tok.text }}</span><template v-else>{{ tok.text }}</template></template>{{ idx < renderedCodeLines.length - 1 ? '\n' : '' }}</span></code></pre>
          </div>
        </div>

        <!-- 10. Binary / Archive Download Fallback Card -->
        <div
          v-else
          class="flex flex-1 flex-col items-center justify-center p-6 text-center wa-reading-stage"
        >
          <div
            class="w-full max-w-sm space-y-4 rounded-2xl border p-6 shadow-sm wa-elevated"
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
                <template v-if="formatFileBytes(activeFile.sizeBytes)">
                  · {{ formatFileBytes(activeFile.sizeBytes) }}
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
    </div>
  </section>
</template>
