<script setup lang="ts">
import { computed, ref } from 'vue';
import {
  AlertCircle,
  ArrowUp,
  Compass,
  GitFork,
  Hammer,
  Loader2,
  Presentation,
  Square,
  X,
} from 'lucide-vue-next';
import { useRouter } from 'vue-router';
import { useConversationStore } from '@/stores/conversation';
import { useTurnStore } from '@/stores/turn';

const router = useRouter();
const conversationStore = useConversationStore();
const turnStore = useTurnStore();

const inputText = ref('');
const isComposing = ref(false);
const lastCompositionEndAt = ref<number | null>(null);
const isSubmitting = ref(false);

const canSend = computed(
  () =>
    inputText.value.trim().length > 0 &&
    !isSubmitting.value &&
    !turnStore.isRunning &&
    !conversationStore.forking,
);

const isDraftWebApp = computed(
  () =>
    !conversationStore.activeConversation &&
    conversationStore.selectedDraftMode === 'web_app',
);

function toggleDraftWebApp(): void {
  conversationStore.selectedDraftMode =
    conversationStore.selectedDraftMode === 'web_app' ? 'chat' : 'web_app';
}

function setDraftText(text: string): void {
  inputText.value = text;
}

defineExpose({ setDraftText });

function handleCompositionEnd(event: CompositionEvent): void {
  isComposing.value = false;
  lastCompositionEndAt.value = event.timeStamp;
}

async function handleFork(targetMode: 'chat' | 'web_app'): Promise<void> {
  const forked = await conversationStore.forkActiveConversation(targetMode);
  if (forked) {
    await router.push({
      name: 'conversation',
      params: { conversationId: String(forked.id) },
    });
  }
}

async function handleSubmit(): Promise<void> {
  const trimmed = inputText.value.trim();
  if (!trimmed || isSubmitting.value || turnStore.isRunning || conversationStore.forking) {
    return;
  }

  const capturedSelectionNonce = conversationStore.selectionNonce;
  const wasDraft = conversationStore.activeConversation === null;
  const initialConvId = conversationStore.activeConversationId;
  isSubmitting.value = true;
  try {
    const conv = await conversationStore.ensureConversationForSubmit(trimmed);
    if (
      !conv ||
      conversationStore.selectionNonce !== capturedSelectionNonce ||
      (wasDraft &&
        conversationStore.activeConversationId !== null &&
        conversationStore.activeConversationId !== conv.id) ||
      (!wasDraft && conversationStore.activeConversationId !== initialConvId)
    ) {
      return;
    }

    if (wasDraft) {
      await router.replace({
        name: 'conversation',
        params: { conversationId: String(conv.id) },
      });
      if (conversationStore.selectionNonce !== capturedSelectionNonce) {
        return;
      }
    }

    const ok = await turnStore.submitTurn(conv.id, trimmed);
    if (ok) {
      inputText.value = '';
    }
  } catch (err) {
    if (
      conversationStore.selectionNonce === capturedSelectionNonce &&
      conversationStore.activeConversationId === initialConvId
    ) {
      turnStore.errorMessage =
        err instanceof Error ? err.message : '创建会话或发送消息失败';
    }
  } finally {
    isSubmitting.value = false;
  }
}

function handleEnter(event: KeyboardEvent): void {
  if (event.shiftKey) return;
  event.preventDefault();

  // Cross-browser IME-safe Enter guard (native isComposing, VK_PROCESSKEY 229, and Safari WebKit 165004 window)
  if (
    isComposing.value ||
    event.isComposing ||
    event.keyCode === 229 ||
    (lastCompositionEndAt.value !== null &&
      event.timeStamp > 0 &&
      Math.abs(event.timeStamp - lastCompositionEndAt.value) < 50)
  ) {
    return;
  }

  void handleSubmit();
}
</script>

<template>
  <div class="px-4 pt-1 pb-3 sm:px-6 wa-canvas-bg">
    <div class="mx-auto w-full max-w-3xl space-y-2.5">
      <!-- Error / 409 Banner (preserves draft inputText) -->
      <div
        v-if="turnStore.errorMessage"
        role="alert"
        data-testid="turn-error-banner"
        class="flex items-center justify-between gap-2 rounded-2xl border border-red-500/30 bg-red-500/10 px-3.5 py-2 text-xs text-red-600 dark:text-red-300 wa-enter"
      >
        <span class="flex items-center gap-1.5">
          <AlertCircle class="h-3.5 w-3.5 shrink-0 text-red-500" aria-hidden="true" />
          <span>{{ turnStore.errorMessage }}</span>
        </span>
        <button
          type="button"
          class="rounded-md px-1.5 py-0.5 font-medium text-red-500 hover:bg-red-500/10"
          @click="turnStore.errorMessage = null"
        >
          关闭
        </button>
      </div>

      <!-- Kimi-Style Capability Pills Row Above Composer -->
      <div
        role="group"
        aria-label="能力模式选择"
        class="flex flex-wrap items-center gap-2 px-0.5"
      >
        <button
          v-if="!conversationStore.activeConversation"
          type="button"
          data-testid="mode-capsule-web_app"
          :aria-pressed="isDraftWebApp"
          class="inline-flex min-h-8 items-center gap-1.5 rounded-full border px-3.5 py-1 text-xs font-medium shadow-2xs transition"
          :style="
            isDraftWebApp
              ? 'background-color: var(--wa-brand-soft); border-color: color-mix(in oklab, var(--wa-brand) 45%, transparent); color: var(--wa-brand-text)'
              : 'background-color: var(--wa-bg-elevated); border-color: var(--wa-border); color: var(--wa-text-secondary)'
          "
          @click="toggleDraftWebApp"
        >
          <Hammer class="h-3.5 w-3.5" aria-hidden="true" />
          <span>构建应用</span>
        </button>

        <button
          type="button"
          disabled
          aria-disabled="true"
          data-testid="mode-capsule-ppt"
          title="即将上线 (M4)"
          class="inline-flex min-h-8 cursor-not-allowed items-center gap-1.5 rounded-full border px-3.5 py-1 text-xs font-medium opacity-55 wa-elevated"
          style="color: var(--wa-text-muted)"
        >
          <Presentation class="h-3.5 w-3.5" aria-hidden="true" />
          <span>PPT 生成</span>
        </button>

        <button
          type="button"
          disabled
          aria-disabled="true"
          data-testid="mode-capsule-deep_research"
          title="即将上线 (M4)"
          class="inline-flex min-h-8 cursor-not-allowed items-center gap-1.5 rounded-full border px-3.5 py-1 text-xs font-medium opacity-55 wa-elevated"
          style="color: var(--wa-text-muted)"
        >
          <Compass class="h-3.5 w-3.5" aria-hidden="true" />
          <span>深度研究</span>
        </button>
      </div>

      <!-- Kimi / DeepSeek Floating Rounded-3xl Composer Card -->
      <form
        class="wa-composer-card rounded-3xl border px-4 pt-3 pb-2.5 transition"
        @submit.prevent="handleSubmit"
      >
        <label for="composer-textarea" class="visually-hidden">消息输入</label>
        <textarea
          id="composer-textarea"
          v-model="inputText"
          data-testid="composer-input"
          rows="2"
          :placeholder="
            conversationStore.currentMode === 'web_app'
              ? '让 Web-Agent 帮你构建一个网页应用，例如：做一个作品集网站…'
              : '尽管问，或选择上方能力开启 Agent 任务…'
          "
          class="wa-autogrow-textarea bg-transparent px-0.5 py-0.5 text-[14.5px] leading-relaxed outline-none"
          style="color: var(--wa-text-primary)"
          @compositionstart="isComposing = true"
          @compositionend="handleCompositionEnd"
          @keydown.enter="handleEnter"
        />

        <!-- Bottom Inline Controls Bar inside Card -->
        <div class="mt-2 flex flex-wrap items-center justify-between gap-2 pt-1">
          <!-- Left: Active Special Mode Chip (Kimi-style) or Cross-Mode Fork Action -->
          <div class="flex flex-wrap items-center gap-1.5">
            <!-- Draft mode: show active blue chip when web_app is toggled on (click × to exit back to chat) -->
            <button
              v-if="isDraftWebApp"
              type="button"
              data-testid="active-draft-mode-chip"
              aria-label="退出构建应用模式，返回普通对话"
              class="inline-flex min-h-7.5 items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-medium transition hover:opacity-85"
              style="background-color: var(--wa-brand-soft); color: var(--wa-brand-text)"
              @click="conversationStore.selectedDraftMode = 'chat'"
            >
              <Hammer class="h-3.5 w-3.5" aria-hidden="true" />
              <span>构建应用</span>
              <X class="h-3 w-3 opacity-75" aria-hidden="true" />
            </button>

            <!-- Active chat conversation: only fork-to-webapp action (no redundant '纯对话模式' badge) -->
            <button
              v-else-if="conversationStore.canForkToWebApp"
              type="button"
              data-testid="fork-to-webapp-btn"
              :disabled="conversationStore.forking || turnStore.isRunning"
              class="inline-flex min-h-7.5 items-center gap-1.5 rounded-full border border-emerald-500/30 bg-emerald-500/10 px-3 py-1 text-xs font-medium transition hover:bg-emerald-500/18 disabled:cursor-not-allowed disabled:opacity-50"
              style="color: var(--wa-emerald-text)"
              @click="handleFork('web_app')"
            >
              <Loader2
                v-if="conversationStore.forking"
                class="h-3.5 w-3.5 animate-spin"
                aria-hidden="true"
              />
              <GitFork v-else class="h-3.5 w-3.5" aria-hidden="true" />
              <span>基于此对话构建应用</span>
            </button>

            <!-- Active web_app conversation: compact active mode tag + fork-to-chat -->
            <template
              v-else-if="conversationStore.activeConversation?.mode === 'web_app'"
            >
              <span
                data-testid="locked-mode-badge"
                class="inline-flex min-h-7.5 items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-medium"
                style="background-color: var(--wa-brand-soft); color: var(--wa-brand-text)"
              >
                <Hammer class="h-3.5 w-3.5" aria-hidden="true" />
                <span>构建应用</span>
              </span>

              <button
                v-if="conversationStore.canForkToChat"
                type="button"
                data-testid="fork-to-chat-btn"
                :disabled="conversationStore.forking || turnStore.isRunning"
                class="inline-flex min-h-7.5 items-center gap-1.5 rounded-full border px-3 py-1 text-xs font-medium transition hover:bg-black/[0.04] disabled:cursor-not-allowed disabled:opacity-50 dark:hover:bg-white/[0.05]"
                style="border-color: var(--wa-border); color: var(--wa-text-secondary)"
                @click="handleFork('chat')"
              >
                <GitFork class="h-3.5 w-3.5" aria-hidden="true" />
                <span>派生纯对话</span>
              </button>
            </template>
          </div>

          <!-- Right: Circular Send / Stop Button -->
          <div class="flex items-center gap-2">
            <button
              v-if="turnStore.isRunning"
              type="button"
              data-testid="composer-stop-btn"
              aria-label="停止生成"
              :disabled="turnStore.turnStatus === 'STOPPING'"
              class="flex h-8.5 w-8.5 shrink-0 items-center justify-center rounded-full bg-red-600 text-white shadow-xs transition hover:bg-red-700 disabled:opacity-50"
              @click="turnStore.stopActiveTurn()"
            >
              <Square class="h-3.5 w-3.5 fill-current" aria-hidden="true" />
            </button>

            <button
              v-else
              type="submit"
              data-testid="composer-send-btn"
              aria-label="发送"
              :disabled="!canSend"
              class="flex h-8.5 w-8.5 shrink-0 items-center justify-center rounded-full shadow-xs transition disabled:cursor-not-allowed disabled:opacity-35"
              style="background-color: var(--wa-brand); color: var(--wa-brand-fg)"
              @click.prevent="handleSubmit"
            >
              <ArrowUp class="h-4 w-4 stroke-[2.25]" aria-hidden="true" />
            </button>
          </div>
        </div>
      </form>

      <p class="text-center text-[11px]" style="color: var(--wa-text-muted)">
        内容由 AI 生成，请仔细甄别 · Enter 发送，Shift+Enter 换行
      </p>
    </div>
  </div>
</template>
