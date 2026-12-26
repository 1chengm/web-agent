<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import {
  ArrowUpRight,
  Check,
  Code2,
  Copy,
  Eye,
  Maximize2,
  Minimize2,
  ShieldCheck,
  Sparkles,
} from 'lucide-vue-next';
import type { ArtifactBlock } from '@/types/message';
import { copyTextToClipboard } from '@/utils/clipboard';
import { useTheme } from '@/utils/theme';
import {
  buildWidgetProxyUrl,
  buildWidgetSrcdoc,
  clampWidgetHeight,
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
  (e: 'promote-task', payload: { title: string; code: string }): void;
}>();

const { resolvedTheme } = useTheme();

const activeTab = ref<'preview' | 'code'>('preview');
const isFullscreen = ref(false);
const copied = ref(false);
const promptNotice = ref<string | null>(null);
const iframeRef = ref<HTMLIFrameElement | null>(null);
const widgetToken = generateWidgetToken();
const proxyReady = ref(false);

const sandboxOrigin = computed(() => getSandboxOrigin());
const isCrossOriginProxy = computed(() => sandboxOrigin.value.length > 0);

const widgetTitle = computed(() => props.block.title?.trim() || '交互式组件');
const widgetCode = computed(() => {
  const raw = props.block.meta?.code;
  return typeof raw === 'string' ? raw : '';
});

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
  return buildWidgetSrcdoc(
    widgetCode.value,
    theme,
    readThemeCssVars(theme),
    widgetToken,
    WIDGET_CHANNEL,
  );
});

let copyTimer: ReturnType<typeof setTimeout> | null = null;
let noticeTimer: ReturnType<typeof setTimeout> | null = null;

function pushRenderToProxy(): void {
  if (!isCrossOriginProxy.value) return;
  const win = iframeRef.value?.contentWindow;
  if (!win) return;
  const theme = resolvedTheme.value;
  const srcdoc = buildWidgetSrcdoc(
    widgetCode.value,
    theme,
    readThemeCssVars(theme),
    widgetToken,
    WIDGET_INNER_CHANNEL,
  );
  win.postMessage(
    {
      channel: WIDGET_CHANNEL,
      token: widgetToken,
      type: 'render',
      payload: { srcdoc },
    },
    sandboxOrigin.value,
  );
}

function pushThemeUpdate(): void {
  const win = iframeRef.value?.contentWindow;
  if (!win) return;
  const theme = resolvedTheme.value;
  const targetOrigin = isCrossOriginProxy.value ? sandboxOrigin.value : '*';
  try {
    win.postMessage(
      {
        channel: WIDGET_CHANNEL,
        token: widgetToken,
        type: 'theme',
        payload: {
          theme,
          cssVars: readThemeCssVars(theme),
        },
      },
      targetOrigin,
    );
  } catch {
    // Ignore transient postMessage errors during iframe mount/unmount
  }
}

function handleProxyLoad(): void {
  if (isCrossOriginProxy.value && !proxyReady.value) {
    pushRenderToProxy();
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
    pushRenderToProxy();
    return;
  }

  if (data.type === 'resize') {
    const nextHeight = clampWidgetHeight(data.payload?.height);
    frameHeight.value = nextHeight;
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

function handleKeyDown(event: KeyboardEvent): void {
  if (event.key === 'Escape' && isFullscreen.value) {
    isFullscreen.value = false;
  }
}

async function handleCopyCode(): Promise<void> {
  if (!widgetCode.value) return;
  const ok = await copyTextToClipboard(widgetCode.value);
  if (!ok) return;
  copied.value = true;
  if (copyTimer) clearTimeout(copyTimer);
  copyTimer = setTimeout(() => {
    copied.value = false;
  }, 2000);
}

function handlePromoteToTask(): void {
  if (props.busy) return;
  emit('promote-task', {
    title: widgetTitle.value,
    code: widgetCode.value,
  });
}

watch(resolvedTheme, () => {
  pushThemeUpdate();
});

watch(widgetCode, () => {
  if (isCrossOriginProxy.value && proxyReady.value) {
    pushRenderToProxy();
  }
});

watch(activeTab, (tab) => {
  if (tab === 'preview') {
    proxyReady.value = false;
  }
});

onMounted(() => {
  if (typeof window !== 'undefined') {
    window.addEventListener('message', handleWindowMessage);
    window.addEventListener('keydown', handleKeyDown);
  }
});

onBeforeUnmount(() => {
  if (copyTimer) clearTimeout(copyTimer);
  if (noticeTimer) clearTimeout(noticeTimer);
  if (typeof window !== 'undefined') {
    window.removeEventListener('message', handleWindowMessage);
    window.removeEventListener('keydown', handleKeyDown);
  }
});
</script>

<template>
  <section
    data-testid="inline-widget-card"
    :class="
      isFullscreen
        ? 'fixed inset-4 z-50 flex flex-col overflow-hidden rounded-2xl border shadow-2xl wa-elevated'
        : 'min-w-0 max-w-full overflow-hidden rounded-2xl border shadow-2xs wa-elevated'
    "
    style="border-color: var(--wa-border-strong)"
  >
    <!-- Header Toolbar -->
    <header
      class="flex flex-wrap items-center justify-between gap-2 border-b px-3.5 py-2 wa-subtle"
      style="border-color: var(--wa-border)"
    >
      <div class="flex min-w-0 items-center gap-2">
        <Sparkles class="h-3.5 w-3.5 shrink-0" style="color: var(--wa-brand)" aria-hidden="true" />
        <span
          class="truncate text-xs font-semibold tracking-tight"
          style="color: var(--wa-text-primary)"
        >
          {{ widgetTitle }}
        </span>
        <span
          data-testid="widget-sandbox-badge"
          class="hidden shrink-0 items-center gap-1 rounded-full px-2 py-0.5 text-[10.5px] font-medium sm:inline-flex"
          style="background-color: var(--wa-emerald-soft); color: var(--wa-emerald-text)"
          :title="isCrossOriginProxy ? '运行于独立无 Cookie 跨源双层沙箱' : '运行于不透明空源严格 CSP 沙箱'"
        >
          <ShieldCheck class="h-3 w-3" aria-hidden="true" />
          <span>{{ isCrossOriginProxy ? '跨源沙箱' : '隔离沙箱' }}</span>
        </span>
      </div>

      <div class="flex shrink-0 items-center gap-1">
        <!-- Preview / Code Switcher -->
        <div
          class="inline-flex items-center rounded-lg border p-0.5 wa-surface"
          style="border-color: var(--wa-border)"
        >
          <button
            type="button"
            data-testid="widget-tab-preview"
            class="inline-flex items-center gap-1 rounded-md px-2 py-0.5 text-[11px] font-medium transition"
            :style="
              activeTab === 'preview'
                ? 'background-color: var(--wa-brand-soft); color: var(--wa-brand-text)'
                : 'color: var(--wa-text-muted)'
            "
            @click="activeTab = 'preview'"
          >
            <Eye class="h-3 w-3" aria-hidden="true" />
            <span>预览</span>
          </button>
          <button
            type="button"
            data-testid="widget-tab-code"
            class="inline-flex items-center gap-1 rounded-md px-2 py-0.5 text-[11px] font-medium transition"
            :style="
              activeTab === 'code'
                ? 'background-color: var(--wa-brand-soft); color: var(--wa-brand-text)'
                : 'color: var(--wa-text-muted)'
            "
            @click="activeTab = 'code'"
          >
            <Code2 class="h-3 w-3" aria-hidden="true" />
            <span>源码</span>
          </button>
        </div>

        <button
          type="button"
          data-testid="widget-copy-btn"
          title="复制源码"
          class="inline-flex h-7 items-center gap-1 rounded-lg px-2 text-[11px] font-medium transition hover:bg-black/[0.05] dark:hover:bg-white/[0.06]"
          style="color: var(--wa-text-secondary)"
          @click="handleCopyCode"
        >
          <Check v-if="copied" class="h-3.5 w-3.5 text-emerald-500" aria-hidden="true" />
          <Copy v-else class="h-3.5 w-3.5" aria-hidden="true" />
          <span class="hidden sm:inline">{{ copied ? '已复制' : '复制' }}</span>
        </button>

        <button
          v-if="canPromoteToTask"
          type="button"
          data-testid="widget-promote-task-btn"
          :disabled="busy"
          title="升格至 Task 模式继续开发并发布为独立网页"
          class="inline-flex h-7 items-center gap-1 rounded-lg border px-2 text-[11px] font-medium transition hover:opacity-85 disabled:cursor-not-allowed disabled:opacity-45 wa-surface"
          style="border-color: var(--wa-border); color: var(--wa-brand-text)"
          @click="handlePromoteToTask"
        >
          <span>转到 Task</span>
          <ArrowUpRight class="h-3 w-3" aria-hidden="true" />
        </button>

        <button
          type="button"
          data-testid="widget-fullscreen-btn"
          :title="isFullscreen ? '退出全屏 (Esc)' : '全屏查看'"
          class="inline-flex h-7 w-7 items-center justify-center rounded-lg transition hover:bg-black/[0.05] dark:hover:bg-white/[0.06]"
          style="color: var(--wa-text-secondary)"
          @click="isFullscreen = !isFullscreen"
        >
          <Minimize2 v-if="isFullscreen" class="h-3.5 w-3.5" aria-hidden="true" />
          <Maximize2 v-else class="h-3.5 w-3.5" aria-hidden="true" />
        </button>
      </div>
    </header>

    <div
      v-if="promptNotice"
      role="status"
      data-testid="widget-prompt-notice"
      class="border-b px-3.5 py-1.5 text-[11.5px]"
      style="background-color: var(--wa-brand-soft); border-color: var(--wa-border); color: var(--wa-brand-text)"
    >
      {{ promptNotice }}
    </div>

    <!-- Preview Stage -->
    <div
      v-if="activeTab === 'preview'"
      :class="isFullscreen ? 'min-h-0 flex-1' : 'w-full'"
      style="background-color: var(--wa-bg-surface)"
    >
      <iframe
        v-if="isCrossOriginProxy"
        ref="iframeRef"
        data-testid="widget-sandbox-iframe"
        :src="proxyUrl"
        sandbox="allow-scripts allow-same-origin allow-forms"
        referrerpolicy="no-referrer"
        class="block w-full border-0 bg-transparent transition-[height] duration-150"
        :style="isFullscreen ? 'height: 100%;' : `height: ${frameHeight}px;`"
        :title="widgetTitle"
        @load="handleProxyLoad"
      />
      <iframe
        v-else
        ref="iframeRef"
        data-testid="widget-sandbox-iframe"
        :srcdoc="localSrcdoc"
        sandbox="allow-scripts allow-forms"
        referrerpolicy="no-referrer"
        class="block w-full border-0 bg-transparent transition-[height] duration-150"
        :style="isFullscreen ? 'height: 100%;' : `height: ${frameHeight}px;`"
        :title="widgetTitle"
      />
    </div>

    <!-- Safe Read-Only Source View (Zero v-html) -->
    <div
      v-else
      :class="isFullscreen ? 'min-h-0 flex-1 overflow-auto' : 'max-h-[420px] overflow-auto'"
      class="wa-code-surface"
    >
      <pre class="p-3.5 font-mono text-[12px] leading-relaxed text-slate-100"><code>{{ widgetCode }}</code></pre>
    </div>
  </section>

  <!-- Fullscreen Backdrop -->
  <div
    v-if="isFullscreen"
    class="fixed inset-0 z-40 bg-slate-950/45 backdrop-blur-[2px]"
    aria-hidden="true"
    @click="isFullscreen = false"
  />
</template>
