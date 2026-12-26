<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, reactive, ref, watch } from 'vue';
import {
  AlertTriangle,
  ArrowDown,
  Check,
  Copy,
  Crosshair,
  FileText,
  GitFork,
  Loader2,
  Pencil,
  RefreshCw,
  Square,
} from 'lucide-vue-next';
import { useAuthStore } from '@/stores/auth';
import { useConversationStore } from '@/stores/conversation';
import { useFileArtifactStore } from '@/stores/fileArtifact';
import { usePptStore } from '@/stores/ppt';
import { useSiteStore } from '@/stores/site';
import { useTurnStore } from '@/stores/turn';
import type {
  ArtifactBlock,
  AttachmentBlock,
  AttachmentItem,
  ChatMessage,
  SelectionBlock,
  SenderBlock,
} from '@/types/message';
import {
  formatSelectionBadgeLocation,
  getSelectionKey,
  type VisualSelectionTarget,
} from '@/types/selection';
import { buildCopyAnnouncement, copyTextToClipboard } from '@/utils/clipboard';
import MessageBlockList from './MessageBlockList.vue';
import TurnUsagePopover from './TurnUsagePopover.vue';

const props = withDefaults(
  defineProps<{
    centeredEmpty?: boolean;
  }>(),
  {
    centeredEmpty: false,
  },
);

const emit = defineEmits<{
  (e: 'use-prompt', text: string): void;
  (e: 'navigate-conversation', conversationId: number): void;
}>();

const authStore = useAuthStore();
const conversationStore = useConversationStore();
const turnStore = useTurnStore();
const siteStore = useSiteStore();
const fileArtifactStore = useFileArtifactStore();
const pptStore = usePptStore();

const scrollContainer = ref<HTMLElement | null>(null);
const showScrollBottom = ref(false);

const editingMessageId = ref<number | null>(null);
const editDraft = ref('');
const editError = ref<string | null>(null);
const isEditSubmitting = ref(false);
const isEditComposing = ref(false);
const lastEditCompositionEndAt = ref<number | null>(null);
const editTextareaRef = ref<HTMLTextAreaElement | null>(null);

const copyState = reactive<Record<string, 'copied' | 'failed' | undefined>>({});
const copyAnnouncement = reactive<Record<string, string>>({});
const copyTimers = new Map<string, ReturnType<typeof setTimeout>>();

onBeforeUnmount(() => {
  for (const timer of copyTimers.values()) {
    clearTimeout(timer);
  }
  copyTimers.clear();
});

watch(
  () => conversationStore.activeConversationId,
  () => {
    editingMessageId.value = null;
    editDraft.value = '';
    editError.value = null;
    isEditSubmitting.value = false;
  },
);

const lastUserMessageId = computed<number | null>(() => {
  const list = conversationStore.messages;
  for (let i = list.length - 1; i >= 0; i -= 1) {
    if (list[i].role === 'user') {
      return list[i].id;
    }
  }
  return null;
});

const lastInheritedMessageId = computed<number | null>(() => {
  const list = conversationStore.messages;
  for (let i = list.length - 1; i >= 0; i -= 1) {
    if (list[i].inherited) {
      return list[i].id;
    }
  }
  return null;
});

const starterPrompts = computed(() => {
  if (conversationStore.currentMode === 'task') {
    return [
      {
        tag: '网页应用',
        text: '做一个精品手冲咖啡馆官网，包含菜单卡片和门店预约表单',
      },
      {
        tag: '数据分析',
        text: '用 Python 生成一份季度营收模拟数据 CSV，并绘制中文高清趋势图表与 Markdown 分析报告',
      },
      {
        tag: '效率工具',
        text: '构建一个简洁美观的番茄钟与待办事项管理面板',
      },
    ];
  }
  if (conversationStore.currentMode === 'ppt') {
    return [
      {
        tag: '季度复盘',
        text: '制作一份 8 页的 Q4 产品增长复盘汇报 PPT，包含核心数据图表与下季度规划',
      },
      {
        tag: '融资路演',
        text: '策划一份 AI 创意工作台项目融资路演 PPT，覆盖痛点、方案、市场规模与商业模式',
      },
      {
        tag: '方案提案',
        text: '根据我上传的参考文档梳理一份结构清晰的客户方案提案 PPT 大纲',
      },
    ];
  }
  return [
    {
      tag: '架构设计',
      text: '帮我梳理一个前后端分离项目的鉴权与 SSE 流式架构方案',
    },
    {
      tag: '原理解析',
      text: '用通俗易懂的语言解释 Vite 与 Webpack 的构建差异',
    },
    {
      tag: '产品共创',
      text: '我们一起来头脑风暴一个独立开发者的 SaaS 产品点子',
    },
  ];
});

const showLiveTurn = computed(
  () =>
    turnStore.isRunning ||
    turnStore.streamingBlocks.length > 0 ||
    turnStore.liveStatus !== null ||
    turnStore.connectionState === 'reconnecting' ||
    turnStore.connectionState === 'error',
);

function getMessagePlainText(msg: ChatMessage): string {
  const fromBlocks = msg.blocks
    .filter((b) => b.type === 'text')
    .map((b) => (b as { text: string }).text)
    .join('\n');
  return fromBlocks || msg.textPreview || '';
}

function getMessageSelections(msg: ChatMessage): VisualSelectionTarget[] {
  const items: VisualSelectionTarget[] = [];
  for (const blk of msg.blocks) {
    if (blk.type === 'selection') {
      items.push(...(blk as SelectionBlock).items);
    }
  }
  return items;
}

function getMessageAttachments(msg: ChatMessage): AttachmentItem[] {
  const items: AttachmentItem[] = [];
  for (const blk of msg.blocks) {
    if (blk.type === 'attachment') {
      items.push(...(blk as AttachmentBlock).items);
    }
  }
  return items;
}

function getMessageSender(msg: ChatMessage): SenderBlock | null {
  for (const blk of msg.blocks) {
    if (blk.type === 'sender') {
      return blk;
    }
  }
  return null;
}

function formatSenderChannelTag(channel?: string): string {
  if (!channel) return '';
  const lower = channel.trim().toLowerCase();
  if (lower === 'feishu') return '飞书';
  if (lower === 'qq_bot') return 'QQ';
  if (lower === 'telegram') return 'TG';
  return channel;
}

function formatAttachmentBytes(bytes?: number): string {
  if (!bytes || !Number.isFinite(bytes) || bytes <= 0) return '';
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

function formatHistorySelectionSnippet(text?: string | null): string {
  if (!text) return '';
  const cleaned = text.replace(/\s+/g, ' ').trim();
  if (!cleaned) return '';
  return cleaned.length > 20 ? `${cleaned.slice(0, 19)}…` : cleaned;
}

function handleHistorySelectionClick(target: VisualSelectionTarget): void {
  if (target.kind === 'web_element') {
    const filePath = target.filePath || target.ownerFilePath;
    const line = target.filePath ? target.line : target.ownerLine;
    if (filePath) {
      void siteStore.jumpToSourceLocation(filePath, line);
    }
    return;
  }
  pptStore.selectPage(target.pageIndex);
  pptStore.toggleCanvas(true);
}

async function startInlineEdit(msg: ChatMessage): Promise<void> {
  if (turnStore.isRunning || msg.id !== lastUserMessageId.value) return;
  editingMessageId.value = msg.id;
  editDraft.value = getMessagePlainText(msg);
  editError.value = null;
  await nextTick();
  editTextareaRef.value?.focus();
}

function cancelInlineEdit(): void {
  if (isEditSubmitting.value) return;
  editingMessageId.value = null;
  editDraft.value = '';
  editError.value = null;
}

function handleEditCompositionEnd(event: CompositionEvent): void {
  isEditComposing.value = false;
  lastEditCompositionEndAt.value = event.timeStamp;
}

function handleEditEnter(event: KeyboardEvent, msg: ChatMessage): void {
  if (event.shiftKey) return;
  event.preventDefault();

  if (
    isEditComposing.value ||
    event.isComposing ||
    event.keyCode === 229 ||
    (lastEditCompositionEndAt.value !== null &&
      event.timeStamp > 0 &&
      Math.abs(event.timeStamp - lastEditCompositionEndAt.value) < 50)
  ) {
    return;
  }

  void submitInlineEdit(msg);
}

async function submitInlineEdit(msg: ChatMessage): Promise<void> {
  const trimmed = editDraft.value.trim();
  const convId = conversationStore.activeConversationId ?? msg.conversationId;
  if (!trimmed || convId == null || isEditSubmitting.value || turnStore.isRunning) {
    return;
  }

  isEditSubmitting.value = true;
  editError.value = null;
  try {
    const ok = await turnStore.editLastTurn(convId, trimmed, msg.id);
    if (ok) {
      editingMessageId.value = null;
      editDraft.value = '';
      editError.value = null;
    } else {
      editError.value = turnStore.errorMessage || '编辑并重新回答失败，请稍后重试';
    }
  } finally {
    isEditSubmitting.value = false;
  }
}

async function handleCopyMessage(key: string, text: string): Promise<void> {
  if (!text) return;
  const existing = copyTimers.get(key);
  if (existing) clearTimeout(existing);

  const ok = await copyTextToClipboard(text);
  copyState[key] = ok ? 'copied' : 'failed';
  copyAnnouncement[key] = '';
  await nextTick();
  copyAnnouncement[key] = buildCopyAnnouncement(ok);

  const timer = setTimeout(() => {
    delete copyState[key];
    copyAnnouncement[key] = '';
    copyTimers.delete(key);
  }, 2000);
  copyTimers.set(key, timer);
}

const usagePopoverCloseSignal = ref(0);

function handlePreviewArtifact(block: ArtifactBlock): void {
  if (block.kind === 'ppt' || block.kind === 'ppt_file') {
    void pptStore.openCanvasForArtifact(block, conversationStore.activeConversationId);
    return;
  }
  if (block.kind === 'workspace_file') {
    fileArtifactStore.openFromBlock(block);
    return;
  }
  if (block.version == null) return;
  fileArtifactStore.setPreferredTaskView('web_app');
  siteStore.selectPreviewVersion(
    block.version,
    block.previewUrl,
    authStore.user?.id ?? null,
    true,
  );
}

const canPromoteWidgetToTask = computed(
  () =>
    conversationStore.currentMode === 'chat' &&
    conversationStore.activeConversationId !== null,
);

function handleWidgetSendPrompt(text: string): void {
  const convId = conversationStore.activeConversationId;
  const trimmed = text.trim();
  if (!trimmed || convId == null || turnStore.isRunning) return;
  void turnStore.submitTurn(convId, trimmed);
}

async function handlePromoteWidgetToTask(payload: {
  title: string;
  code: string;
}): Promise<void> {
  const convId = conversationStore.activeConversationId;
  if (convId == null || turnStore.isRunning || conversationStore.forking) return;
  const promoted = await conversationStore.promoteConversationById(convId, {
    targetMode: 'task',
  });
  if (!promoted) return;
  emit('navigate-conversation', promoted.id);
  const snippet = payload.code.slice(0, 6000);
  emit(
    'use-prompt',
    `请基于刚刚生成的交互式原型「${payload.title}」，在 Task 模式构建成可独立发布的完整 Vue 3 网页应用并优化布局与交互：\n\n\`\`\`html\n${snippet}\n\`\`\``,
  );
}

function handleScroll(): void {
  usagePopoverCloseSignal.value += 1;
  const el = scrollContainer.value;
  if (!el) return;
  const distanceFromBottom = el.scrollHeight - el.scrollTop - el.clientHeight;
  showScrollBottom.value = distanceFromBottom > 180;
}

async function scrollToBottom(): Promise<void> {
  await nextTick();
  if (scrollContainer.value) {
    scrollContainer.value.scrollTop = scrollContainer.value.scrollHeight;
    showScrollBottom.value = false;
  }
}

watch(
  () => [
    conversationStore.messages.length,
    turnStore.streamingBlocks.length,
    turnStore.liveStatus?.text,
  ],
  () => {
    if (!showScrollBottom.value) {
      void scrollToBottom();
    }
  },
);
</script>

<template>
  <div
    ref="scrollContainer"
    data-testid="chat-stream"
    class="relative min-w-0 w-full max-w-full overflow-x-hidden px-3 sm:px-6 wa-canvas-bg"
    :class="props.centeredEmpty ? 'shrink-0 pt-4 pb-3' : 'flex-1 overflow-y-auto py-5 sm:py-6'"
    @scroll.passive="handleScroll"
  >
    <div
      class="mx-auto flex w-full max-w-3xl min-w-0 flex-col"
      :class="props.centeredEmpty ? 'space-y-3 pb-1' : 'space-y-6 pb-4'"
    >
      <!-- Load Older Messages -->
      <div v-if="conversationStore.hasMoreMessages" class="flex justify-center">
        <button
          type="button"
          :disabled="conversationStore.loadingMoreMessages"
          class="rounded-full border px-4 py-1.5 text-xs font-medium transition hover:shadow-2xs disabled:opacity-50 wa-surface"
          style="color: var(--wa-text-secondary)"
          @click="conversationStore.loadOlderMessages()"
        >
          {{ conversationStore.loadingMoreMessages ? '加载中...' : '加载更多历史消息' }}
        </button>
      </div>

      <!-- Loading Detail Skeleton -->
      <div
        v-if="conversationStore.loadingDetail && conversationStore.messages.length === 0"
        class="space-y-5 py-6"
      >
        <div class="ml-auto h-11 w-1/2 animate-pulse rounded-2xl wa-subtle" />
        <div class="h-24 w-3/4 animate-pulse rounded-2xl wa-subtle" />
      </div>

      <!-- Empty / Welcome State (DeepSeek Minimalist Centered Greeting with Epsilon Emblem) -->
      <div
        v-else-if="
          !conversationStore.activeConversation &&
          conversationStore.messages.length === 0 &&
          !showLiveTurn
        "
        data-testid="welcome-empty-state"
        class="flex flex-col items-center justify-center text-center wa-enter"
        :class="props.centeredEmpty ? 'py-2' : 'py-14'"
      >
        <div class="flex items-center gap-3.5">
          <!-- Pixel-Art Epsilon Emblem (exclusive to centered chat welcome) -->
          <svg
            xmlns="http://www.w3.org/2000/svg"
            viewBox="0 0 20 28"
            shape-rendering="crispEdges"
            aria-hidden="true"
            data-testid="welcome-pixel-epsilon"
            class="h-10 w-auto shrink-0"
          >
            <g class="fill-[#163160] dark:fill-[#7FA7F8]">
              <rect x="4" y="0" width="12" height="1" />
              <rect x="3" y="1" width="14" height="1" />
              <rect x="2" y="2" width="16" height="1" />
              <rect x="1" y="3" width="18" height="1" />
              <rect x="0" y="4" width="20" height="1" />
              <rect x="0" y="5" width="7" height="1" />
              <rect x="13" y="5" width="7" height="1" />
              <rect x="0" y="6" width="6" height="1" />
              <rect x="14" y="6" width="6" height="1" />
              <rect x="0" y="7" width="5" height="2" />
              <rect x="15" y="7" width="5" height="2" />
              <rect x="0" y="9" width="5" height="1" />
              <rect x="0" y="10" width="6" height="1" />
              <rect x="0" y="11" width="7" height="1" />
              <rect x="1" y="12" width="12" height="1" />
              <rect x="2" y="13" width="11" height="2" />
              <rect x="1" y="15" width="12" height="1" />
              <rect x="0" y="16" width="7" height="1" />
              <rect x="0" y="17" width="6" height="1" />
              <rect x="0" y="18" width="5" height="3" />
              <rect x="15" y="21" width="5" height="1" />
              <rect x="0" y="21" width="5" height="1" />
              <rect x="0" y="22" width="6" height="1" />
              <rect x="14" y="22" width="6" height="1" />
              <rect x="0" y="23" width="7" height="1" />
              <rect x="13" y="23" width="7" height="1" />
              <rect x="0" y="24" width="20" height="4" />
            </g>
            <!-- Signature gold pixel accent -->
            <rect x="18" y="19" width="2" height="2" fill="#F2C91D" />
          </svg>
          <h2
            class="text-xl font-semibold tracking-tight sm:text-[26px]"
            style="color: var(--wa-text-primary)"
          >
            {{
              conversationStore.currentMode === 'task'
                ? '今天想完成什么工作任务？'
                : conversationStore.currentMode === 'ppt'
                  ? '今天想制作什么演示文稿？'
                  : '你好，我能帮什么忙吗？'
            }}
          </h2>
        </div>

        <p
          v-if="!props.centeredEmpty"
          class="mt-3 max-w-lg text-sm leading-relaxed"
          style="color: var(--wa-text-muted)"
        >
          {{
            conversationStore.currentMode === 'task'
              ? '内置隔离容器沙箱、Python/Node 运行时与平台技能库，既可开发 Vue 网页应用，也可上传数据分析制图与生成文档报告。'
              : conversationStore.currentMode === 'ppt'
                ? '输入主题或上传参考文档（PDF/DOCX/MD/TXT），先共创清晰大纲，再逐页流式生成与导出可编辑 .pptx。'
                : '支持深度思考、联网搜索、工具调用链路追踪与跨会话长期记忆，随时为你解答问题。'
          }}
        </p>

        <div
          v-if="!props.centeredEmpty"
          class="mt-8 grid w-full max-w-xl gap-2.5"
        >
          <button
            v-for="item in starterPrompts"
            :key="item.text"
            type="button"
            class="group flex items-center justify-between gap-3 rounded-2xl border px-4 py-3 text-left text-[13.5px] transition hover:border-blue-500/35 hover:shadow-xs wa-elevated"
            @click="emit('use-prompt', item.text)"
          >
            <span class="min-w-0 font-normal" style="color: var(--wa-text-primary)">
              {{ item.text }}
            </span>
            <span
              class="shrink-0 rounded-full px-2.5 py-0.5 text-[11px] font-medium wa-subtle"
              style="color: var(--wa-text-muted)"
            >
              {{ item.tag }}
            </span>
          </button>
        </div>
      </div>

      <!-- Message History -->
      <template v-for="msg in conversationStore.messages" :key="msg.id">
        <!-- User Bubble or Inline Edit Form for Last User Message -->
        <div
          v-if="msg.role === 'user'"
          class="wa-msg-group flex min-w-0 max-w-full flex-col items-end gap-1.5 wa-enter"
        >
          <!-- Inline Edit State -->
          <div
            v-if="editingMessageId === msg.id"
            data-testid="edit-last-user-box"
            class="wa-inline-edit-box w-full max-w-[88%] rounded-2xl border p-3 shadow-xs wa-elevated"
            style="border-color: var(--wa-border-strong)"
          >
            <label :for="`edit-user-msg-${msg.id}`" class="visually-hidden">编辑最后一条提问</label>
            <textarea
              :id="`edit-user-msg-${msg.id}`"
              :ref="
                (el) => {
                  editTextareaRef = (el as HTMLTextAreaElement | null) ?? null;
                }
              "
              v-model="editDraft"
              data-testid="edit-last-user-textarea"
              rows="3"
              class="wa-autogrow-textarea w-full border-0 bg-transparent text-[14.5px] leading-relaxed outline-none focus:outline-none focus:ring-0"
              style="color: var(--wa-text-primary)"
              @compositionstart="isEditComposing = true"
              @compositionend="handleEditCompositionEnd"
              @keydown.enter="handleEditEnter($event, msg)"
              @keydown.esc.prevent="cancelInlineEdit"
            />

            <p
              v-if="editError"
              role="alert"
              data-testid="edit-last-user-error"
              class="mt-2 rounded-xl bg-red-500/10 px-3 py-1.5 text-xs text-red-600 dark:text-red-400"
            >
              {{ editError }}
            </p>

            <p
              v-if="conversationStore.isTaskMode"
              class="mt-1.5 text-[11px]"
              style="color: var(--wa-text-muted)"
            >
              提示：编辑重跑仅回滚对话上下文，不会回滚沙箱工作区中已落盘的文件。
            </p>

            <div class="mt-2.5 flex items-center justify-end gap-2">
              <button
                type="button"
                data-testid="edit-last-user-cancel-btn"
                :disabled="isEditSubmitting"
                class="inline-flex min-h-8 items-center justify-center rounded-xl border px-3 py-1 text-xs font-medium transition hover:bg-black/[0.04] disabled:opacity-50 dark:hover:bg-white/[0.05] wa-surface"
                style="color: var(--wa-text-secondary)"
                @click="cancelInlineEdit"
              >
                取消
              </button>
              <button
                type="button"
                data-testid="edit-last-user-submit-btn"
                :disabled="!editDraft.trim() || isEditSubmitting || turnStore.isRunning"
                class="inline-flex min-h-8 items-center justify-center gap-1.5 rounded-xl px-3.5 py-1 text-xs font-semibold shadow-2xs transition disabled:cursor-not-allowed disabled:opacity-40"
                style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
                @click="submitInlineEdit(msg)"
              >
                <Loader2 v-if="isEditSubmitting" class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                <span>发送并重新回答</span>
              </button>
            </div>
          </div>

          <!-- Read-only User Bubble -->
          <template v-else>
            <div
              v-if="getMessageSender(msg)"
              data-testid="user-sender-badge"
              class="inline-flex items-center gap-1.5 pr-1 text-[11px]"
              style="color: var(--wa-text-muted)"
            >
              <span class="font-medium">{{ getMessageSender(msg)!.label }}</span>
              <span
                v-if="formatSenderChannelTag(getMessageSender(msg)!.channel)"
                class="rounded px-1 py-0.5 text-[10px] leading-none wa-subtle"
              >
                {{ formatSenderChannelTag(getMessageSender(msg)!.channel) }}
              </span>
            </div>

            <div
              class="min-w-0 max-w-[90%] sm:max-w-[85%] rounded-2xl px-3.5 py-2.5 sm:px-4 sm:py-3 text-[14.5px] leading-relaxed whitespace-pre-wrap break-words [overflow-wrap:anywhere]"
              style="background-color: var(--wa-user-bubble); color: var(--wa-text-primary)"
            >
              <!-- Read-only Uploaded Attachment Chips attached to this user turn -->
              <div
                v-if="getMessageAttachments(msg).length > 0"
                data-testid="user-attachment-chips"
                class="mb-2 flex flex-wrap items-center gap-1.5 whitespace-normal"
              >
                <span
                  v-for="(att, aIdx) in getMessageAttachments(msg)"
                  :key="`${msg.id}-att-${att.artifactId}-${aIdx}`"
                  :data-testid="`history-attachment-chip-${aIdx + 1}`"
                  class="inline-flex max-w-full items-center gap-1.5 rounded-xl border px-2.5 py-1 text-xs wa-surface"
                  style="color: var(--wa-text-primary)"
                >
                  <FileText class="h-3.5 w-3.5 shrink-0 text-amber-600 dark:text-amber-400" aria-hidden="true" />
                  <span class="max-w-[200px] truncate font-medium">{{ att.filename }}</span>
                  <span
                    v-if="formatAttachmentBytes(att.sizeBytes)"
                    class="shrink-0 text-[10.5px]"
                    style="color: var(--wa-text-muted)"
                  >
                    {{ formatAttachmentBytes(att.sizeBytes) }}
                  </span>
                </span>
              </div>

              <!-- Read-only Selection Chips attached to this user turn -->
              <div
                v-if="getMessageSelections(msg).length > 0"
                data-testid="user-selection-chips"
                class="mb-2 flex flex-wrap items-center gap-1.5 whitespace-normal"
              >
                <button
                  v-for="(sel, sIdx) in getMessageSelections(msg)"
                  :key="`${msg.id}-${getSelectionKey(sel)}-${sIdx}`"
                  type="button"
                  :data-testid="`history-selection-chip-${sIdx + 1}`"
                  class="inline-flex max-w-full items-center gap-1 rounded-lg border px-2 py-0.5 text-[11px] transition hover:opacity-85 wa-surface"
                  style="border-color: color-mix(in oklab, var(--wa-brand) 30%, transparent)"
                  @click="handleHistorySelectionClick(sel)"
                >
                  <Crosshair class="h-3 w-3 shrink-0" style="color: var(--wa-brand)" aria-hidden="true" />
                  <span class="font-mono font-semibold" style="color: var(--wa-brand-text)">
                    #{{ sIdx + 1 }}
                  </span>
                  <span class="shrink-0 font-mono font-medium" style="color: var(--wa-text-primary)">
                    {{ formatSelectionBadgeLocation(sel) }}
                  </span>
                  <span
                    v-if="formatHistorySelectionSnippet(sel.textSnippet)"
                    class="max-w-[130px] truncate"
                    style="color: var(--wa-text-secondary)"
                  >
                    "{{ formatHistorySelectionSnippet(sel.textSnippet) }}"
                  </span>
                </button>
              </div>
              {{ getMessagePlainText(msg) }}
            </div>

            <div class="wa-msg-hover-actions flex items-center gap-1 pr-1">
              <span class="relative inline-flex items-center">
                <button
                  type="button"
                  :aria-label="
                    copyState[`user-${msg.id}`] === 'copied'
                      ? '已复制用户消息'
                      : '复制这条用户消息'
                  "
                  :data-copied="copyState[`user-${msg.id}`] === 'copied' ? '' : undefined"
                  :data-failed="copyState[`user-${msg.id}`] === 'failed' ? '' : undefined"
                  title="复制"
                  class="inline-flex min-h-7 min-w-7 items-center justify-center rounded-lg p-1.5 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.06]"
                  style="color: var(--wa-text-muted)"
                  @click="handleCopyMessage(`user-${msg.id}`, getMessagePlainText(msg))"
                >
                  <Check
                    v-if="copyState[`user-${msg.id}`] === 'copied'"
                    class="h-3.5 w-3.5 text-emerald-500"
                    aria-hidden="true"
                  />
                  <Copy v-else class="h-3.5 w-3.5" aria-hidden="true" />
                </button>
                <span
                  role="status"
                  class="pointer-events-none text-[11px] transition-opacity duration-150"
                  :class="
                    copyAnnouncement[`user-${msg.id}`] ? 'ml-0.5 opacity-100' : 'w-0 overflow-hidden opacity-0'
                  "
                  :style="
                    copyState[`user-${msg.id}`] === 'failed'
                      ? 'color: #ef4444'
                      : 'color: var(--wa-text-muted)'
                  "
                >
                  {{ copyAnnouncement[`user-${msg.id}`] }}
                </span>
              </span>

              <button
                v-if="msg.id === lastUserMessageId && !turnStore.isRunning"
                type="button"
                data-testid="edit-last-user-msg-btn"
                aria-label="编辑并重新回答"
                title="编辑并重新回答"
                class="inline-flex min-h-7 min-w-7 items-center justify-center rounded-lg p-1.5 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.06]"
                style="color: var(--wa-text-muted)"
                @click="startInlineEdit(msg)"
              >
                <Pencil class="h-3.5 w-3.5" aria-hidden="true" />
              </button>
            </div>
          </template>
        </div>

        <!-- Assistant / Tool Message (Clean Borderless DeepSeek Flow) -->
        <article v-else class="wa-msg-group flex min-w-0 max-w-full flex-col gap-2.5 wa-enter">
          <MessageBlockList
            :blocks="msg.blocks"
            :active-version="siteStore.activePreviewVersion"
            :published-version="siteStore.site?.currentVersion"
            :elapsed-ms="msg.usage?.elapsedMs ?? null"
            :can-promote-to-task="canPromoteWidgetToTask"
            :busy="turnStore.isRunning || conversationStore.forking"
            @preview-artifact="handlePreviewArtifact"
            @send-prompt="handleWidgetSendPrompt"
            @promote-task="handlePromoteWidgetToTask"
          />

          <!-- Clean Assistant Action & Meta Footer -->
          <div
            class="flex flex-wrap items-center justify-between gap-2 pt-0.5 text-xs"
            style="color: var(--wa-text-muted)"
          >
            <div class="flex items-center gap-1.5">
              <span
                v-if="getMessagePlainText(msg)"
                class="relative inline-flex items-center"
              >
                <button
                  type="button"
                  :aria-label="
                    copyState[`assistant-${msg.id}`] === 'copied'
                      ? '已复制助手回复'
                      : '复制这条助手回复'
                  "
                  :data-copied="copyState[`assistant-${msg.id}`] === 'copied' ? '' : undefined"
                  :data-failed="copyState[`assistant-${msg.id}`] === 'failed' ? '' : undefined"
                  title="复制回复"
                  class="inline-flex min-h-7 min-w-7 items-center justify-center rounded-lg p-1.5 transition hover:bg-black/[0.05] dark:hover:bg-white/[0.06]"
                  style="color: var(--wa-text-muted)"
                  @click="handleCopyMessage(`assistant-${msg.id}`, getMessagePlainText(msg))"
                >
                  <Check
                    v-if="copyState[`assistant-${msg.id}`] === 'copied'"
                    class="h-3.5 w-3.5 text-emerald-500"
                    aria-hidden="true"
                  />
                  <Copy v-else class="h-3.5 w-3.5" aria-hidden="true" />
                </button>
                <span
                  role="status"
                  class="pointer-events-none text-[11px] transition-opacity duration-150"
                  :class="
                    copyAnnouncement[`assistant-${msg.id}`]
                      ? 'ml-0.5 opacity-100'
                      : 'w-0 overflow-hidden opacity-0'
                  "
                  :style="
                    copyState[`assistant-${msg.id}`] === 'failed'
                      ? 'color: #ef4444'
                      : 'color: var(--wa-text-muted)'
                  "
                >
                  {{ copyAnnouncement[`assistant-${msg.id}`] }}
                </span>
              </span>

              <span
                v-if="msg.finishReason === 'interrupted'"
                class="rounded-full bg-amber-500/12 px-2 py-0.5 text-[11px] font-medium text-amber-600 dark:text-amber-400"
              >
                已中断生成
              </span>
              <span
                v-else-if="msg.finishReason === 'error'"
                class="rounded-full bg-red-500/12 px-2 py-0.5 text-[11px] font-medium text-red-600 dark:text-red-400"
              >
                生成异常结束
              </span>
            </div>

            <TurnUsagePopover
              v-if="msg.usage"
              :usage="msg.usage"
              :anchor-id="`msg-${msg.id}`"
              :close-signal="usagePopoverCloseSignal"
            />
          </div>
        </article>

        <!-- Minimal Fork Boundary Divider Below Last Inherited Message -->
        <div
          v-if="lastInheritedMessageId !== null && msg.id === lastInheritedMessageId"
          data-testid="fork-divider"
          role="separator"
          class="flex items-center gap-3 py-1 text-[11px]"
          style="color: var(--wa-text-muted)"
        >
          <span class="h-px flex-1" style="background-color: var(--wa-border)" aria-hidden="true" />
          <span class="inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 wa-surface">
            <GitFork class="h-3 w-3 opacity-70" aria-hidden="true" />
            <span>
              {{
                conversationStore.activeConversation?.parentConversationId != null
                  ? `从会话 #${conversationStore.activeConversation.parentConversationId} 分叉至此`
                  : '历史对话分叉至此'
              }}
            </span>
          </span>
          <span class="h-px flex-1" style="background-color: var(--wa-border)" aria-hidden="true" />
        </div>
      </template>

      <!-- Live Streaming Turn (Seamless Borderless Flow Matching Finalized Reply) -->
      <div
        v-if="showLiveTurn"
        data-testid="live-turn-panel"
        class="flex min-w-0 max-w-full flex-col gap-3 wa-enter"
      >
        <div class="flex items-center justify-between gap-2">
          <div
            v-if="turnStore.streamingBlocks.length === 0"
            class="inline-flex items-center gap-2 rounded-xl px-2.5 py-1.5 text-[13px] font-medium wa-subtle"
            style="color: var(--wa-text-primary)"
          >
            <Loader2
              v-if="turnStore.isRunning"
              class="h-3.5 w-3.5 animate-spin"
              style="color: var(--wa-brand)"
              aria-hidden="true"
            />
            <span>{{ turnStore.liveStatus?.text || '正在思考与准备中…' }}</span>
          </div>
          <span v-else />

          <button
            v-if="turnStore.isRunning"
            type="button"
            data-testid="stream-stop-btn"
            aria-label="停止生成"
            :disabled="turnStore.turnStatus === 'STOPPING'"
            class="inline-flex min-h-7 items-center gap-1.5 rounded-full border border-red-500/30 bg-red-500/10 px-3 py-1 text-xs font-medium text-red-600 transition hover:bg-red-500/15 disabled:opacity-50 dark:text-red-300"
            @click="turnStore.stopActiveTurn()"
          >
            <Square class="h-3 w-3 fill-current" aria-hidden="true" />
            <span>停止</span>
          </button>
        </div>

        <MessageBlockList
          v-if="turnStore.streamingBlocks.length > 0"
          :blocks="turnStore.streamingBlocks"
          :active-version="siteStore.activePreviewVersion"
          :published-version="siteStore.site?.currentVersion"
          :live-status-text="turnStore.liveStatus?.text ?? null"
          :can-promote-to-task="canPromoteWidgetToTask"
          :busy="turnStore.isRunning || conversationStore.forking"
          streaming
          @preview-artifact="handlePreviewArtifact"
          @send-prompt="handleWidgetSendPrompt"
          @promote-task="handlePromoteWidgetToTask"
        />

        <!-- SSE Reconnect / Error Banner -->
        <div
          v-if="turnStore.connectionState === 'reconnecting'"
          role="status"
          aria-live="polite"
          class="flex items-center gap-2 rounded-xl bg-amber-500/10 px-3 py-2 text-xs text-amber-700 dark:text-amber-300"
        >
          <Loader2 class="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
          <span>连接波动，正在尝试断线重连 (seq={{ turnStore.lastSeq }})…</span>
        </div>

        <div
          v-else-if="turnStore.connectionState === 'error'"
          role="alert"
          class="flex items-center justify-between gap-2 rounded-xl border border-red-500/30 bg-red-500/10 px-3 py-2 text-xs text-red-600 dark:text-red-300"
        >
          <span class="flex items-center gap-1.5">
            <AlertTriangle class="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span>{{ turnStore.errorMessage || '实时流连接断开' }}</span>
          </span>
          <button
            type="button"
            class="inline-flex items-center gap-1 rounded-lg border border-red-500/30 px-2 py-1 font-medium hover:bg-red-500/15 wa-surface"
            @click="turnStore.retryStream()"
          >
            <RefreshCw class="h-3 w-3" aria-hidden="true" />
            <span>重试</span>
          </button>
        </div>

        <div
          v-if="turnStore.streamingUsage"
          class="flex justify-end"
        >
          <TurnUsagePopover
            :usage="turnStore.streamingUsage"
            anchor-id="live"
            :close-signal="usagePopoverCloseSignal"
          />
        </div>
      </div>
    </div>

    <!-- Floating Circular Scroll-to-Bottom Button (aligned right so it never covers center text) -->
    <div
      v-if="showScrollBottom"
      class="pointer-events-none sticky bottom-3 flex justify-end pr-1"
    >
      <button
        type="button"
        aria-label="滚动到最新消息"
        title="回到底部"
        class="pointer-events-auto inline-flex h-8 w-8 items-center justify-center rounded-full border shadow-sm transition hover:shadow-md wa-elevated wa-enter"
        style="color: var(--wa-text-secondary)"
        @click="scrollToBottom"
      >
        <ArrowDown class="h-3.5 w-3.5" aria-hidden="true" />
      </button>
    </div>
  </div>
</template>
