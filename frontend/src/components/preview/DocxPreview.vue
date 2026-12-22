<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { AlertCircle, Loader2, RotateCcw, ZoomIn, ZoomOut } from 'lucide-vue-next';

const props = defineProps<{
  blob: Blob;
  filename: string;
}>();

const bodyHostRef = ref<HTMLElement | null>(null);
const styleHostRef = ref<HTMLElement | null>(null);
const rendering = ref(true);
const renderError = ref<string | null>(null);
const zoom = ref(100);
const pageCount = ref(0);
const statusAnnouncement = ref('');

let renderNonce = 0;

function setZoom(next: number): void {
  const clamped = Math.min(160, Math.max(60, next));
  zoom.value = clamped;
  statusAnnouncement.value = `文档缩放 ${clamped}%`;
}

async function renderDocx(): Promise<void> {
  const host = bodyHostRef.value;
  const styleHost = styleHostRef.value;
  if (!host || !styleHost) return;

  const nonce = ++renderNonce;
  rendering.value = true;
  renderError.value = null;
  pageCount.value = 0;
  host.replaceChildren();
  styleHost.replaceChildren();

  try {
    const [{ renderAsync }, arrayBuffer] = await Promise.all([
      import('docx-preview'),
      props.blob.arrayBuffer(),
    ]);
    if (nonce !== renderNonce) return;

    await renderAsync(arrayBuffer, host, styleHost, {
      className: 'wa-docx',
      inWrapper: true,
      ignoreWidth: false,
      ignoreHeight: false,
      ignoreFonts: false,
      breakPages: true,
      renderHeaders: true,
      renderFooters: true,
      renderFootnotes: true,
      renderEndnotes: true,
      useBase64URL: true,
      trimXmlDeclaration: true,
    });
    if (nonce !== renderNonce) return;

    // 防御性清理：确保渲染出的文档 DOM 不含脚本节点
    host.querySelectorAll('script').forEach((el) => el.remove());
    pageCount.value = host.querySelectorAll('section.wa-docx').length || 1;
  } catch (err) {
    if (nonce !== renderNonce) return;
    renderError.value = err instanceof Error ? err.message : 'Word 文档解析失败，请直接下载查看';
  } finally {
    if (nonce === renderNonce) {
      rendering.value = false;
    }
  }
}

onMounted(() => {
  void renderDocx();
});

watch(
  () => props.blob,
  () => {
    void renderDocx();
  },
);

onBeforeUnmount(() => {
  renderNonce += 1;
  bodyHostRef.value?.replaceChildren();
  styleHostRef.value?.replaceChildren();
});
</script>

<template>
  <div data-testid="docx-preview" class="flex min-h-0 flex-1 flex-col overflow-hidden">
    <!-- Compact Document Reader Sub-toolbar -->
    <div
      role="toolbar"
      aria-label="Word 文档缩放控制"
      class="flex shrink-0 items-center justify-between gap-2 border-b px-3.5 py-1.5 wa-surface"
      style="border-color: var(--wa-border)"
    >
      <div class="flex items-center gap-2 text-[11px]" style="color: var(--wa-text-muted)">
        <span class="font-medium" style="color: var(--wa-text-secondary)">Word 文档</span>
        <span v-if="pageCount > 0" class="rounded-md px-1.5 py-0.5 font-mono wa-subtle">
          共 {{ pageCount }} 页
        </span>
      </div>

      <div role="group" aria-label="缩放比例" class="flex items-center gap-1">
        <button
          type="button"
          aria-label="缩小文档"
          title="缩小"
          :disabled="zoom <= 60"
          class="inline-flex min-h-6 min-w-6 items-center justify-center rounded-md p-1 transition hover:bg-black/[0.05] disabled:opacity-40 dark:hover:bg-white/[0.08]"
          style="color: var(--wa-text-secondary)"
          @click="setZoom(zoom - 10)"
        >
          <ZoomOut class="h-3.5 w-3.5" aria-hidden="true" />
        </button>
        <span
          class="min-w-[44px] text-center font-mono text-[11px] font-medium tabular-nums"
          style="color: var(--wa-text-primary)"
        >
          {{ zoom }}%
        </span>
        <button
          type="button"
          aria-label="放大文档"
          title="放大"
          :disabled="zoom >= 160"
          class="inline-flex min-h-6 min-w-6 items-center justify-center rounded-md p-1 transition hover:bg-black/[0.05] disabled:opacity-40 dark:hover:bg-white/[0.08]"
          style="color: var(--wa-text-secondary)"
          @click="setZoom(zoom + 10)"
        >
          <ZoomIn class="h-3.5 w-3.5" aria-hidden="true" />
        </button>
        <button
          v-if="zoom !== 100"
          type="button"
          aria-label="重置缩放为 100%"
          title="重置 100%"
          class="inline-flex min-h-6 min-w-6 items-center justify-center rounded-md p-1 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.08]"
          style="color: var(--wa-text-muted)"
          @click="setZoom(100)"
        >
          <RotateCcw class="h-3 w-3" aria-hidden="true" />
        </button>
      </div>
    </div>

    <p role="status" class="visually-hidden">{{ statusAnnouncement }}</p>

    <!-- Paper Reading Desk -->
    <div class="relative min-h-0 flex-1 overflow-auto wa-reading-stage">
      <div
        v-if="rendering"
        class="absolute inset-0 z-10 flex flex-col items-center justify-center gap-2 text-xs wa-reading-stage"
        style="color: var(--wa-text-muted)"
      >
        <Loader2 class="h-5 w-5 animate-spin" style="color: var(--wa-brand)" aria-hidden="true" />
        <span>正在排版渲染 {{ filename }}…</span>
      </div>

      <div
        v-else-if="renderError"
        role="alert"
        class="flex h-full flex-col items-center justify-center gap-2.5 p-6 text-center"
      >
        <AlertCircle class="h-6 w-6 text-red-500" aria-hidden="true" />
        <p class="max-w-md text-xs text-red-600 dark:text-red-400">{{ renderError }}</p>
      </div>

      <div ref="styleHostRef" class="hidden" aria-hidden="true" />
      <div
        v-show="!renderError"
        class="mx-auto w-fit origin-top py-5 transition-transform duration-150"
        :style="{ zoom: `${zoom}%` }"
      >
        <div ref="bodyHostRef" class="wa-docx-host" />
      </div>
    </div>
  </div>
</template>

<style scoped>
.wa-docx-host :deep(.wa-docx-wrapper) {
  background: transparent !important;
  padding: 0 20px 24px !important;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 18px;
}

.wa-docx-host :deep(section.wa-docx) {
  color-scheme: light;
  background-color: #ffffff !important;
  color: #111827;
  border-radius: 10px;
  border: 1px solid rgba(15, 23, 42, 0.08);
  box-shadow:
    0 10px 28px -8px rgba(15, 23, 42, 0.14),
    0 2px 6px rgba(15, 23, 42, 0.05) !important;
  margin-bottom: 0 !important;
}
</style>
