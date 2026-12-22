<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import {
  AlertCircle,
  Check,
  Copy,
  FileSpreadsheet,
  Loader2,
  Search,
  X,
} from 'lucide-vue-next';
import { copyTextToClipboard } from '@/utils/clipboard';

interface ParsedCell {
  text: string;
  numeric: boolean;
  colSpan: number;
  rowSpan: number;
  hidden: boolean;
}

interface ParsedSheet {
  name: string;
  totalRows: number;
  totalCols: number;
  colLabels: string[];
  rows: ParsedCell[][];
  truncatedRows: boolean;
  truncatedCols: boolean;
}

const MAX_PREVIEW_ROWS = 1000;
const MAX_PREVIEW_COLS = 80;

const props = defineProps<{
  blob: Blob;
  filename: string;
}>();

const loading = ref(true);
const parseError = ref<string | null>(null);
const sheets = ref<ParsedSheet[]>([]);
const activeSheetIndex = ref(0);
const searchQuery = ref('');
const useFirstRowHeader = ref(true);
const selectedCell = ref<{ r: number; c: number; text: string } | null>(null);
const copiedCell = ref(false);
const statusAnnouncement = ref('');

let parseNonce = 0;

function toColumnLetter(index: number): string {
  let n = index;
  let result = '';
  while (n >= 0) {
    result = String.fromCharCode((n % 26) + 65) + result;
    n = Math.floor(n / 26) - 1;
  }
  return result;
}

async function parseWorkbook(): Promise<void> {
  const nonce = ++parseNonce;
  loading.value = true;
  parseError.value = null;
  sheets.value = [];
  activeSheetIndex.value = 0;
  searchQuery.value = '';
  selectedCell.value = null;

  try {
    const [XLSX, buffer] = await Promise.all([import('xlsx'), props.blob.arrayBuffer()]);
    if (nonce !== parseNonce) return;

    const wb = XLSX.read(buffer, { type: 'array', cellDates: true });
    const parsedList: ParsedSheet[] = [];

    for (const sheetName of wb.SheetNames) {
      const ws = wb.Sheets[sheetName];
      if (!ws) continue;

      const refRange = ws['!ref'];
      if (!refRange) {
        parsedList.push({
          name: sheetName,
          totalRows: 0,
          totalCols: 0,
          colLabels: [],
          rows: [],
          truncatedRows: false,
          truncatedCols: false,
        });
        continue;
      }

      const range = XLSX.utils.decode_range(refRange);
      const totalRows = Math.max(0, range.e.r - range.s.r + 1);
      const totalCols = Math.max(0, range.e.c - range.s.c + 1);
      const cappedRows = Math.min(totalRows, MAX_PREVIEW_ROWS);
      const cappedCols = Math.min(totalCols, MAX_PREVIEW_COLS);

      // 计算合并单元格映射
      const mergeSpanMap = new Map<string, { rowSpan: number; colSpan: number }>();
      const coveredSet = new Set<string>();
      const merges = ws['!merges'] ?? [];
      for (const m of merges) {
        const sr = m.s.r - range.s.r;
        const sc = m.s.c - range.s.c;
        const er = Math.min(m.e.r - range.s.r, cappedRows - 1);
        const ec = Math.min(m.e.c - range.s.c, cappedCols - 1);
        if (sr < 0 || sc < 0 || sr >= cappedRows || sc >= cappedCols) continue;
        const rowSpan = Math.max(1, er - sr + 1);
        const colSpan = Math.max(1, ec - sc + 1);
        mergeSpanMap.set(`${sr}:${sc}`, { rowSpan, colSpan });
        for (let rr = sr; rr <= er; rr += 1) {
          for (let cc = sc; cc <= ec; cc += 1) {
            if (rr !== sr || cc !== sc) {
              coveredSet.add(`${rr}:${cc}`);
            }
          }
        }
      }

      const rows: ParsedCell[][] = [];
      for (let r = 0; r < cappedRows; r += 1) {
        const rowCells: ParsedCell[] = [];
        for (let c = 0; c < cappedCols; c += 1) {
          const key = `${r}:${c}`;
          if (coveredSet.has(key)) {
            rowCells.push({ text: '', numeric: false, colSpan: 1, rowSpan: 1, hidden: true });
            continue;
          }
          const addr = XLSX.utils.encode_cell({ r: range.s.r + r, c: range.s.c + c });
          const cell = ws[addr];
          let text = '';
          let numeric = false;
          if (cell) {
            if (typeof cell.w === 'string') {
              text = cell.w;
            } else if (cell.v instanceof Date) {
              text = cell.v.toISOString().slice(0, 10);
            } else if (cell.v != null) {
              text = String(cell.v);
            }
            numeric = cell.t === 'n';
          }
          const span = mergeSpanMap.get(key);
          rowCells.push({
            text,
            numeric,
            rowSpan: span?.rowSpan ?? 1,
            colSpan: span?.colSpan ?? 1,
            hidden: false,
          });
        }
        rows.push(rowCells);
      }

      const colLabels = Array.from({ length: cappedCols }, (_, idx) => toColumnLetter(idx));
      parsedList.push({
        name: sheetName,
        totalRows,
        totalCols,
        colLabels,
        rows,
        truncatedRows: totalRows > MAX_PREVIEW_ROWS,
        truncatedCols: totalCols > MAX_PREVIEW_COLS,
      });
    }

    sheets.value = parsedList;
  } catch (err) {
    if (nonce !== parseNonce) return;
    parseError.value = err instanceof Error ? err.message : 'Excel 文件解析失败，请直接下载查看';
  } finally {
    if (nonce === parseNonce) {
      loading.value = false;
    }
  }
}

const activeSheet = computed<ParsedSheet | null>(
  () => sheets.value[activeSheetIndex.value] ?? null,
);

const headerRow = computed<ParsedCell[] | null>(() => {
  const s = activeSheet.value;
  if (!s || !useFirstRowHeader.value || s.rows.length === 0) return null;
  // 若首行包含跨行合并单元格，退回纯列标展示避免表格结构错位
  if (s.rows[0].some((cell) => cell.rowSpan > 1)) return null;
  return s.rows[0];
});

const displayRows = computed<Array<{ sourceIndex: number; cells: ParsedCell[] }>>(() => {
  const s = activeSheet.value;
  if (!s) return [];
  const start = headerRow.value ? 1 : 0;
  const q = searchQuery.value.trim().toLowerCase();
  const result: Array<{ sourceIndex: number; cells: ParsedCell[] }> = [];
  for (let i = start; i < s.rows.length; i += 1) {
    const row = s.rows[i];
    if (!q || row.some((c) => !c.hidden && c.text.toLowerCase().includes(q))) {
      result.push({ sourceIndex: i, cells: row });
    }
  }
  return result;
});

function selectSheet(idx: number): void {
  activeSheetIndex.value = idx;
  selectedCell.value = null;
  searchQuery.value = '';
  const name = sheets.value[idx]?.name ?? '';
  statusAnnouncement.value = `已切换工作表 ${name}`;
}

async function copySelectedCell(): Promise<void> {
  if (!selectedCell.value) return;
  const ok = await copyTextToClipboard(selectedCell.value.text);
  if (ok) {
    copiedCell.value = true;
    statusAnnouncement.value = '已复制单元格内容';
    setTimeout(() => {
      copiedCell.value = false;
    }, 1500);
  }
}

onMounted(() => {
  void parseWorkbook();
});

watch(
  () => props.blob,
  () => {
    void parseWorkbook();
  },
);
</script>

<template>
  <div data-testid="excel-preview" class="flex min-h-0 flex-1 flex-col overflow-hidden">
    <!-- Spreadsheet Utility Bar -->
    <div
      role="toolbar"
      aria-label="电子表格预览工具栏"
      class="flex shrink-0 flex-wrap items-center justify-between gap-2 border-b px-3.5 py-1.5 wa-surface"
      style="border-color: var(--wa-border)"
    >
      <div class="flex min-w-0 items-center gap-2">
        <div
          class="flex items-center gap-1.5 rounded-lg border px-2 py-1 wa-subtle"
          style="border-color: var(--wa-border)"
        >
          <Search class="h-3.5 w-3.5 shrink-0" style="color: var(--wa-text-muted)" aria-hidden="true" />
          <input
            v-model="searchQuery"
            type="search"
            data-testid="excel-search-input"
            placeholder="筛选当前工作表…"
            aria-label="筛选当前工作表行"
            class="w-36 bg-transparent text-xs outline-none sm:w-44"
            style="color: var(--wa-text-primary)"
          />
          <button
            v-if="searchQuery"
            type="button"
            aria-label="清除筛选"
            class="rounded p-0.5 hover:bg-black/[0.06] dark:hover:bg-white/[0.08]"
            style="color: var(--wa-text-muted)"
            @click="searchQuery = ''"
          >
            <X class="h-3 w-3" aria-hidden="true" />
          </button>
        </div>

        <span
          v-if="activeSheet"
          class="hidden text-[11px] font-mono tabular-nums sm:inline"
          style="color: var(--wa-text-muted)"
        >
          {{ displayRows.length }} / {{ activeSheet.totalRows }} 行 · {{ activeSheet.totalCols }} 列
        </span>
      </div>

      <div class="flex items-center gap-2">
        <button
          v-if="selectedCell"
          type="button"
          class="inline-flex min-h-6 max-w-[200px] items-center gap-1 rounded-md border px-2 py-0.5 text-[11px] transition hover:bg-black/[0.04] dark:hover:bg-white/[0.06] wa-subtle"
          style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
          :title="`点击复制：${selectedCell.text}`"
          @click="copySelectedCell"
        >
          <Check v-if="copiedCell" class="h-3 w-3 shrink-0 text-emerald-500" aria-hidden="true" />
          <Copy v-else class="h-3 w-3 shrink-0" aria-hidden="true" />
          <span class="truncate font-mono">{{ selectedCell.text || '(空)' }}</span>
        </button>

        <button
          type="button"
          :aria-pressed="useFirstRowHeader"
          class="inline-flex min-h-6 items-center rounded-md border px-2 py-0.5 text-[11px] font-medium transition"
          :style="
            useFirstRowHeader
              ? 'background-color: var(--wa-brand-soft); border-color: color-mix(in oklab, var(--wa-brand) 40%, transparent); color: var(--wa-brand-text)'
              : 'border-color: var(--wa-border); color: var(--wa-text-muted)'
          "
          @click="useFirstRowHeader = !useFirstRowHeader"
        >
          首行作表头
        </button>
      </div>
    </div>

    <p role="status" class="visually-hidden">{{ statusAnnouncement }}</p>

    <!-- Truncation Notice -->
    <div
      v-if="activeSheet && (activeSheet.truncatedRows || activeSheet.truncatedCols)"
      class="shrink-0 border-b bg-amber-500/10 px-3.5 py-1.5 text-[11px] text-amber-700 dark:text-amber-300"
      style="border-color: var(--wa-border)"
    >
      工作表数据较大，当前展示前 {{ MAX_PREVIEW_ROWS }} 行 × {{ MAX_PREVIEW_COLS }} 列预览，完整数据请点击右上角「下载」。
    </div>

    <!-- Body Grid -->
    <div class="relative flex min-h-0 flex-1 flex-col overflow-hidden wa-canvas-bg">
      <div
        v-if="loading"
        class="flex flex-1 flex-col items-center justify-center gap-2 text-xs"
        style="color: var(--wa-text-muted)"
      >
        <Loader2 class="h-5 w-5 animate-spin" style="color: var(--wa-brand)" aria-hidden="true" />
        <span>正在解析工作簿 {{ filename }}…</span>
      </div>

      <div
        v-else-if="parseError"
        role="alert"
        class="flex flex-1 flex-col items-center justify-center gap-2.5 p-6 text-center"
      >
        <AlertCircle class="h-6 w-6 text-red-500" aria-hidden="true" />
        <p class="max-w-md text-xs text-red-600 dark:text-red-400">{{ parseError }}</p>
      </div>

      <div
        v-else-if="!activeSheet || activeSheet.totalRows === 0"
        class="flex flex-1 flex-col items-center justify-center gap-2 p-6 text-xs"
        style="color: var(--wa-text-muted)"
      >
        <FileSpreadsheet class="h-7 w-7 opacity-40" aria-hidden="true" />
        <span>当前工作表为空</span>
      </div>

      <div
        v-else
        tabindex="0"
        role="region"
        :aria-label="`${filename} - ${activeSheet.name} 表格预览`"
        class="min-h-0 flex-1 overflow-auto"
      >
        <table class="w-full border-separate border-spacing-0 text-left text-xs">
          <caption class="visually-hidden">{{ filename }} - {{ activeSheet.name }}</caption>
          <thead class="sticky top-0 z-20">
            <!-- Spreadsheet Column Letter Header (or First-Row Header) -->
            <tr>
              <th
                scope="col"
                class="sticky left-0 z-30 w-10 border-b border-r px-2 py-2 text-center font-mono text-[10.5px] font-medium select-none wa-subtle"
                style="border-color: var(--wa-border); color: var(--wa-text-muted)"
              >
                #
              </th>
              <template v-if="headerRow">
                <template v-for="(cell, cIdx) in headerRow" :key="cIdx">
                  <th
                    v-if="!cell.hidden"
                    scope="col"
                    :colspan="cell.colSpan > 1 ? cell.colSpan : undefined"
                    class="max-w-[260px] truncate whitespace-nowrap border-b border-r px-3 py-2 font-semibold wa-subtle"
                    style="border-color: var(--wa-border); color: var(--wa-text-primary)"
                    :title="cell.text || activeSheet.colLabels[cIdx]"
                  >
                    {{ cell.text || activeSheet.colLabels[cIdx] }}
                  </th>
                </template>
              </template>
              <template v-else>
                <th
                  v-for="label in activeSheet.colLabels"
                  :key="label"
                  scope="col"
                  class="whitespace-nowrap border-b border-r px-3 py-1.5 text-center font-mono text-[11px] font-semibold wa-subtle"
                  style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
                >
                  {{ label }}
                </th>
              </template>
            </tr>
          </thead>

          <tbody>
            <tr
              v-for="rowItem in displayRows"
              :key="rowItem.sourceIndex"
              class="transition-colors hover:bg-black/[0.025] dark:hover:bg-white/[0.03]"
            >
              <th
                scope="row"
                class="sticky left-0 z-10 border-b border-r px-2 py-1.5 text-center font-mono text-[10.5px] font-normal tabular-nums select-none wa-surface"
                style="border-color: var(--wa-border); color: var(--wa-text-muted)"
              >
                {{ rowItem.sourceIndex + 1 }}
              </th>
              <template v-for="(cell, cIdx) in rowItem.cells" :key="cIdx">
                <td
                  v-if="!cell.hidden"
                  :rowspan="cell.rowSpan > 1 ? cell.rowSpan : undefined"
                  :colspan="cell.colSpan > 1 ? cell.colSpan : undefined"
                  class="max-w-[280px] cursor-pointer truncate whitespace-nowrap border-b border-r px-3 py-1.5 align-middle"
                  :class="[
                    cell.numeric ? 'text-right font-mono tabular-nums' : 'text-left',
                    selectedCell?.r === rowItem.sourceIndex && selectedCell?.c === cIdx
                      ? 'ring-2 ring-inset ring-blue-500/70'
                      : '',
                  ]"
                  style="border-color: var(--wa-border); color: var(--wa-text-primary)"
                  :title="cell.text"
                  @click="selectedCell = { r: rowItem.sourceIndex, c: cIdx, text: cell.text }"
                >
                  {{ cell.text }}
                </td>
              </template>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <!-- Bottom Multi-Sheet Tab Strip (follows Modern Web Guidance Tabs semantics) -->
    <div
      v-if="sheets.length > 0"
      class="flex shrink-0 items-center gap-1 overflow-x-auto border-t px-2.5 py-1.5 wa-subtle"
      style="border-color: var(--wa-border)"
      role="tablist"
      aria-label="Excel 工作表切换"
    >
      <button
        v-for="(sheet, idx) in sheets"
        :key="sheet.name"
        type="button"
        role="tab"
        :data-testid="`excel-sheet-tab-${idx}`"
        :aria-selected="idx === activeSheetIndex"
        class="relative inline-flex shrink-0 items-center gap-1.5 rounded-lg border px-2.5 py-1 text-xs font-medium whitespace-nowrap transition"
        :class="idx === activeSheetIndex ? 'wa-elevated shadow-2xs' : 'border-transparent opacity-75 hover:opacity-100'"
        :style="
          idx === activeSheetIndex
            ? 'border-color: color-mix(in oklab, var(--wa-brand) 42%, var(--wa-border)); color: var(--wa-brand-text)'
            : 'color: var(--wa-text-secondary)'
        "
        @click="selectSheet(idx)"
      >
        <span>{{ sheet.name }}</span>
        <span
          class="font-mono text-[10px] opacity-70"
        >
          {{ sheet.totalRows }}
        </span>
      </button>
    </div>
  </div>
</template>
