<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { ArrowUpRight } from 'lucide-vue-next';
import type { ArtifactBlock } from '@/types/message';
import { copyTextToClipboard } from '@/utils/clipboard';
import { useTheme } from '@/utils/theme';
import {
  buildWidgetProxyUrl,
  buildWidgetSrcdoc,
  buildWidgetStreamingSrcdoc,
  clampWidgetHeight,
  extractStreamingWidgetParts,
  generateWidgetToken,
  getSandboxOrigin,
  readThemeCssVars,
  WIDGET_CHANNEL,
  WIDGET_INNER_CHANNEL,
} from '@/utils/widgetSandbox';

const props = withDefaults(
  defineProps<{
    block: ArtifactBlock;
    canPromoteToTask?: boolean;
    busy?: boolean;
  }>(),
  {
    canPromoteToTask: false,
    busy: false,
  },
);

const emit = defineEmits<{
  (e: 'send-prompt', text: string): void;
  (e: 'promote-task', payload: { title: string }): void;
}>();

const { resolvedTheme } = useTheme();

const promptNotice = ref<string | null>(null);
const iframeRef = ref<HTMLIFrameElement | null>(null);
const widgetToken = generateWidgetToken();
const proxyReady = ref(false);
const streamingShellMounted = ref(false);

const sandboxOrigin = computed(() => getSandboxOrigin());
const isCrossOriginProxy = computed(() => sandboxOrigin.value.length > 0);
const isStreaming = computed(() => props.block.status === 'generating');

const widgetTitle = computed(() => props.block.title?.trim() || '交互式组件');
const widgetCode = computed(() => {
  const raw = props.block.meta?.code;
  return typeof raw === 'string' ? raw : '';
});

const streamingParts = computed(() =>
  isStreaming.value ? extractStreamingWidgetParts(widgetCode.value) : { styles: '', bodyHtml: '' },
);

const showSkeleton = computed(
  () => isStreaming.value && streamingParts.value.bodyHtml.length === 0,
);

const showTopBar = computed(
  () => isStreaming.value || props.canPromoteToTask,
);

const frameHeight = ref<number>(clampWidgetHeight(props.block.meta?.heightHint));

const parentOrigin = computed(() =>
  typeof window !== 'undefined' ? window.location.origin : '',
);

const proxyUrl = computed(() =>
  isCrossOriginProxy.value
    ? buildWidgetProxyUrl(sandboxOrigin.value, widgetToken, parentOrigin.value)
    : '',
);

const localSrcdoc = computed(() => {
  if (isCrossOriginProxy.value) return '';
  const theme = resolvedTheme.value;
  if (isStreaming.value) {
    return buildWidgetStreamingSrcdoc(theme, readThemeCssVars(theme), widgetToken, WIDGET_CHANNEL);
  }
  return buildWidgetSrcdoc(
    widgetCode.value,
    theme,
    readThemeCssVars(theme),
    widgetToken,
    WIDGET_CHANNEL,
  );
});

let noticeTimer: ReturnType<typeof setTimeout> | null = null;
let streamPatchTimer: ReturnType<typeof setTimeout> | null = null;

function postToFrame(type: string, payload: Record<string, unknown>): void {
  const win = iframeRef.value?.contentWindow;
  if (!win) return;
  const targetOrigin = isCrossOriginProxy.value ? sandboxOrigin.value : '*';
  try {
    win.postMessage(
      {
        channel: WIDGET_CHANNEL,
        token: widgetToken,
        type,
        payload,
      },
      targetOrigin,
    );
  } catch {
    // Ignore transient postMessage errors during iframe mount/unmount
  }
}

function pushStreamPatch(): void {
  if (!isStreaming.value) return;
  const parts = streamingParts.value;
  if (!parts.bodyHtml) return;
  postToFrame('stream_patch', parts);
}

function pushInitialProxyDoc(): void {
  if (!isCrossOriginProxy.value) return;
  const theme = resolvedTheme.value;
  if (isStreaming.value) {
    const shell = buildWidgetStreamingSrcdoc(
      theme,
      readThemeCssVars(theme),
      widgetToken,
      WIDGET_INNER_CHANNEL,
    );
    postToFrame('render', { srcdoc: shell });
    streamingShellMounted.value = true;
    if (streamPatchTimer) clearTimeout(streamPatchTimer);
    streamPatchTimer = setTimeout(() => {
      pushStreamPatch();
    }, 60);
    return;
  }

  streamingShellMounted.value = false;
  const srcdoc = buildWidgetSrcdoc(
    widgetCode.value,
    theme,
    readThemeCssVars(theme),
    widgetToken,
    WIDGET_INNER_CHANNEL,
  );
  postToFrame('render', { srcdoc });
}

function pushThemeUpdate(): void {
  const theme = resolvedTheme.value;
  postToFrame('theme', {
    theme,
    cssVars: readThemeCssVars(theme),
  });
}

function handleFrameLoad(): void {
  if (isCrossOriginProxy.value) {
    if (!proxyReady.value) {
      pushInitialProxyDoc();
    }
    return;
  }
  if (isStreaming.value) {
    pushStreamPatch();
  }
}

function handleWindowMessage(event: MessageEvent): void {
  const data = event.data as {
    channel?: unknown;
    token?: unknown;
    type?: unknown;
    payload?: Record<string, unknown>;
  } | null;

  if (!data || typeof data !== 'object') return;
  if (data.channel !== WIDGET_CHANNEL || data.token !== widgetToken) return;
  if (iframeRef.value?.contentWindow && event.source !== iframeRef.value.contentWindow) {
    return;
  }
  if (isCrossOriginProxy.value && event.origin !== sandboxOrigin.value) {
    return;
  }

  if (data.type === 'proxy_ready') {
    proxyReady.value = true;
    pushInitialProxyDoc();
    return;
  }

  if (data.type === 'stream_ready') {
    pushStreamPatch();
    return;
  }

  if (data.type === 'resize') {
    frameHeight.value = clampWidgetHeight(data.payload?.height);
    return;
  }

  if (data.type === 'send_prompt') {
    const rawText = typeof data.payload?.text === 'string' ? data.payload.text.trim() : '';
    if (!rawText) return;
    if (props.busy) {
      promptNotice.value = '当前轮次正在生成，请稍后再发起追问';
    } else {
      emit('send-prompt', rawText);
      promptNotice.value = '已将交互参数发送给助手继续分析';
    }
    if (noticeTimer) clearTimeout(noticeTimer);
    noticeTimer = setTimeout(() => {
      promptNotice.value = null;
    }, 2600);
    return;
  }

  if (data.type === 'copy') {
    const rawText = typeof data.payload?.text === 'string' ? data.payload.text : '';
    if (rawText) {
      void copyTextToClipboard(rawText);
    }
  }
}

function handlePromoteToTask(): void {
  if (props.busy || isStreaming.value) return;
  emit('promote-task', { title: widgetTitle.value });
}

watch(resolvedTheme, () => {
  pushThemeUpdate();
});

watch(
  () => props.block.meta?.heightHint,
  (hint) => {
    if (hint != null) {
      frameHeight.value = clampWidgetHeight(hint);
    }
  },
);

watch(isStreaming, (streaming, prevStreaming) => {
  if (!streaming && prevStreaming && isCrossOriginProxy.value) {
    pushInitialProxyDoc();
  }
});

watch(widgetCode, () => {
  if (isStreaming.value) {
    if (isCrossOriginProxy.value && !streamingShellMounted.value && proxyReady.value) {
      pushInitialProxyDoc();
    } else {
      pushStreamPatch();
    }
  } else if (isCrossOriginProxy.value && proxyReady.value) {
    pushInitialProxyDoc();
  }
});

onMounted(() => {
  if (typeof window !== 'undefined') {
    window.addEventListener('message', handleWindowMessage);
  }
});

onBeforeUnmount(() => {
  if (noticeTimer) clearTimeout(noticeTimer);
  if (streamPatchTimer) clearTimeout(streamPatchTimer);
  if (typeof window !== 'undefined') {
    window.removeEventListener('message', handleWindowMessage);
  }
});
</script>

<template>
  <section
    data-testid="inline-widget-card"
    class="min-w-0 max-w-full overflow-hidden rounded-2xl border shadow-2xs"
    style="border-color: var(--wa-border-strong); background-color: var(--wa-bg-surface)"
  >
    <div
      v-if="showTopBar"
      class="flex items-center justify-end gap-2 px-3 pt-2.5"
    >
      <span
        v-if="isStreaming"
        data-testid="widget-streaming-indicator"
        class="inline-flex items-center gap-1.5 text-[11px] font-medium"
        style="color: var(--wa-text-muted)"
      >
        <span class="h-1.5 w-1.5 animate-pulse rounded-full" style="background-color: var(--wa-brand)" aria-hidden="true" />
        <span>正在构建交互界面…</span>
      </span>

      <button
        v-else-if="canPromoteToTask"
        type="button"
        data-testid="widget-promote-task-btn"
        :disabled="busy"
        title="转到 Task 模式深化并发布"
        class="inline-flex h-6.5 items-center gap-0.5 rounded-full border px-2.5 text-[11.5px] font-medium transition hover:opacity-85 disabled:cursor-not-allowed disabled:opacity-45 wa-subtle"
        style="border-color: var(--wa-border); color: var(--wa-brand-text)"
        @click="handlePromoteToTask"
      >
        <span>Task</span>
        <ArrowUpRight class="h-3.5 w-3.5" aria-hidden="true" />
      </button>
    </div>

    <div
      v-if="promptNotice"
      role="status"
      data-testid="widget-prompt-notice"
      class="mx-3 mt-2 rounded-xl px-3 py-1.5 text-[11.5px]"
      style="background-color: var(--wa-brand-soft); color: var(--wa-brand-text)"
    >
      {{ promptNotice }}
    </div>

    <!-- Progressive Streaming Skeleton before HTML body arrives -->
    <div
      v-if="showSkeleton"
      data-testid="widget-streaming-skeleton"
      class="space-y-3 p-4"
    >
      <div class="h-5 w-1/3 animate-pulse rounded-lg wa-subtle" />
      <div class="h-24 w-full animate-pulse rounded-xl wa-subtle" />
      <div class="grid grid-cols-3 gap-2">
        <div class="h-9 animate-pulse rounded-xl wa-subtle" />
        <div class="h-9 animate-pulse rounded-xl wa-subtle" />
        <div class="h-9 animate-pulse rounded-xl wa-subtle" />
      </div>
    </div>

    <!-- Sandboxed Widget Stage -->
    <div v-else class="w-full" style="background-color: var(--wa-bg-surface)">
      <iframe
        v-if="isCrossOriginProxy"
        ref="iframeRef"
        data-testid="widget-sandbox-iframe"
        :src="proxyUrl"
        sandbox="allow-scripts allow-same-origin allow-forms"
        referrerpolicy="no-referrer"
        class="block w-full border-0 bg-transparent transition-[height] duration-150"
        :style="`height: ${frameHeight}px;`"
        :title="widgetTitle"
        @load="handleFrameLoad"
      />
      <iframe
        v-else
        ref="iframeRef"
        data-testid="widget-sandbox-iframe"
        :srcdoc="localSrcdoc"
        sandbox="allow-scripts allow-forms"
        referrerpolicy="no-referrer"
        class="block w-full border-0 bg-transparent transition-[height] duration-150"
        :style="`height: ${frameHeight}px;`"
        :title="widgetTitle"
        @load="handleFrameLoad"
      />
    </div>
  </section>
</template>
