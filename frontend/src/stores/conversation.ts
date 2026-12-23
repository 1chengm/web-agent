import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import * as conversationApi from '@/api/conversation';
import type {
  Conversation,
  ForkConversationRequest,
  PromoteConversationRequest,
  SessionTelemetry,
} from '@/types/conversation';
import type { ChatMessage } from '@/types/message';
import type { UsagePayload } from '@/types/sse';
import { mergeLiveTelemetry } from '@/utils/telemetry';
import { useAuthStore } from './auth';
import { useFileArtifactStore } from './fileArtifact';
import { usePptStore } from './ppt';
import { useSelectionStore } from './selection';
import { useSiteStore } from './site';
import { useTurnStore } from './turn';

export type DraftMode = 'chat' | 'task' | 'ppt';

export const useConversationStore = defineStore('conversation', () => {
  const conversations = ref<Conversation[]>([]);
  const activeConversationId = ref<number | null>(null);
  const activeConversation = ref<Conversation | null>(null);
  const messages = ref<ChatMessage[]>([]);
  const sessionTelemetry = ref<SessionTelemetry | null>(null);
  const hasMoreMessages = ref(false);
  const selectedDraftMode = ref<DraftMode>('chat');
  const loadingList = ref(false);
  const loadingDetail = ref(false);
  const loadingMoreMessages = ref(false);
  const forking = ref(false);
  const deletingId = ref<number | null>(null);
  const error = ref<string | null>(null);
  const _selectionNonce = ref(0);
  const selectionNonce = computed(() => _selectionNonce.value);

  const currentMode = computed(() => activeConversation.value?.mode ?? selectedDraftMode.value);
  const isTaskMode = computed(() => currentMode.value === 'task');
  const isPptMode = computed(() => currentMode.value === 'ppt');

  function upsertConversation(conv: Conversation): void {
    const idx = conversations.value.findIndex((c) => c.id === conv.id);
    if (idx >= 0) {
      conversations.value[idx] = conv;
    } else {
      conversations.value.unshift(conv);
    }
  }

  async function loadConversations(page = 1, size = 30): Promise<Conversation[]> {
    loadingList.value = true;
    error.value = null;
    try {
      const res = await conversationApi.listConversations(page, size);
      conversations.value = res.items;
      return res.items;
    } catch (err) {
      error.value = err instanceof Error ? err.message : '加载会话列表失败';
      return [];
    } finally {
      loadingList.value = false;
    }
  }

  function startNewDraft(mode: DraftMode = 'chat'): void {
    _selectionNonce.value += 1;
    useTurnStore().detachStream();
    activeConversationId.value = null;
    activeConversation.value = null;
    messages.value = [];
    sessionTelemetry.value = null;
    hasMoreMessages.value = false;
    loadingDetail.value = false;
    selectedDraftMode.value = mode;
    error.value = null;
    useSiteStore().resetCanvas();
    useFileArtifactStore().resetCanvas();
    usePptStore().resetCanvas();
    useSelectionStore().reset();
  }

  async function selectConversation(id: number): Promise<void> {
    useTurnStore().detachStream();
    const requestNonce = ++_selectionNonce.value;
    const isSwitchingConversation = activeConversationId.value !== id;
    activeConversationId.value = id;
    loadingDetail.value = true;
    error.value = null;

    if (isSwitchingConversation) {
      activeConversation.value = null;
      messages.value = [];
      sessionTelemetry.value = null;
      hasMoreMessages.value = false;
      useSiteStore().resetCanvas();
      usePptStore().resetCanvas();
      useSelectionStore().reset();
    }

    try {
      const [detail, msgPage] = await Promise.all([
        conversationApi.getConversationDetail(id),
        conversationApi.getConversationMessages(id),
      ]);

      // Ignore stale resolution if user switched again while loading
      if (activeConversationId.value !== id || _selectionNonce.value !== requestNonce) {
        return;
      }

      activeConversation.value = detail.conversation;
      upsertConversation(detail.conversation);
      messages.value = msgPage.items;
      sessionTelemetry.value = detail.telemetry ?? null;
      hasMoreMessages.value = Boolean(msgPage.hasMore);

      const authStore = useAuthStore();
      const siteStore = useSiteStore();
      siteStore.hydrateFromConversation(
        detail.conversation,
        detail.latestArtifact,
        detail.site,
        authStore.user?.id ?? null,
      );
      const fileArtifactStore = useFileArtifactStore();
      if (detail.conversation.mode === 'task') {
        fileArtifactStore.hydrateFromConversation(
          detail.workspaceFiles,
          !siteStore.isCanvasOpen,
        );
        if (siteStore.isCanvasOpen) {
          fileArtifactStore.setPreferredTaskView('web_app');
        }
      } else {
        fileArtifactStore.resetCanvas();
      }
      if (detail.conversation.mode === 'ppt') {
        void usePptStore().hydrateFromConversation(detail.conversation);
      } else {
        usePptStore().resetCanvas();
      }

      // Seamlessly resume in-progress turn stream after page exit, reload, or cross-device switch.
      // Server-reported activeTurn is the source of truth; sessionStorage acts only as fallback.
      const turnStore = useTurnStore();
      const serverActiveTurnId = detail.activeTurn?.turnId ?? null;
      const persistedTurnId = turnStore.getPersistedActiveTurnId(id);
      const lastMsg = msgPage.items[msgPage.items.length - 1];
      const fallbackTurnId =
        persistedTurnId != null &&
        lastMsg?.role === 'user' &&
        lastMsg.turnId === persistedTurnId
          ? persistedTurnId
          : null;
      const resumeTargetTurnId = serverActiveTurnId ?? fallbackTurnId;
      const alreadyFinalized =
        resumeTargetTurnId != null &&
        msgPage.items.some(
          (m) => m.role === 'assistant' && m.turnId === resumeTargetTurnId,
        );

      if (
        resumeTargetTurnId != null &&
        !alreadyFinalized &&
        typeof EventSource !== 'undefined'
      ) {
        turnStore.resumeTurn(resumeTargetTurnId, id, 0);
      } else if (persistedTurnId != null) {
        turnStore.clearPersistedActiveTurn(persistedTurnId);
      }
    } catch (err) {
      if (activeConversationId.value !== id || _selectionNonce.value !== requestNonce) {
        return;
      }
      activeConversation.value = null;
      messages.value = [];
      sessionTelemetry.value = null;
      hasMoreMessages.value = false;
      useSiteStore().resetCanvas();
      usePptStore().resetCanvas();
      useSelectionStore().reset();
      error.value = err instanceof Error ? err.message : '加载会话详情失败';
    } finally {
      if (activeConversationId.value === id && _selectionNonce.value === requestNonce) {
        loadingDetail.value = false;
      }
    }
  }

  async function loadOlderMessages(): Promise<void> {
    const convId = activeConversationId.value;
    if (
      convId == null ||
      !hasMoreMessages.value ||
      loadingMoreMessages.value ||
      messages.value.length === 0
    ) {
      return;
    }

    const positiveIds = messages.value
      .filter((m) => m.id > 0)
      .map((m) => m.id);
    if (positiveIds.length === 0) {
      return;
    }
    const oldestId = Math.min(...positiveIds);

    loadingMoreMessages.value = true;
    try {
      const msgPage = await conversationApi.getConversationMessages(convId, oldestId);
      if (activeConversationId.value !== convId) return;

      const existingIds = new Set(messages.value.map((m) => m.id));
      const older = msgPage.items
        .filter((m) => !existingIds.has(m.id))
        .sort((a, b) => a.id - b.id);
      messages.value = [...older, ...messages.value];
      hasMoreMessages.value = Boolean(msgPage.hasMore);
    } catch (err) {
      if (activeConversationId.value !== convId) return;
      error.value = err instanceof Error ? err.message : '加载历史消息失败';
    } finally {
      loadingMoreMessages.value = false;
    }
  }

  async function ensureConversationForSubmit(
    firstMessagePreview?: string,
  ): Promise<Conversation | null> {
    if (activeConversation.value) {
      return activeConversation.value;
    }
    const capturedNonce = _selectionNonce.value;
    const title = firstMessagePreview
      ? firstMessagePreview.trim().slice(0, 40)
      : undefined;
    const created = await conversationApi.createConversation({
      mode: selectedDraftMode.value,
      title,
    });
    if (
      _selectionNonce.value !== capturedNonce ||
      activeConversationId.value !== null ||
      activeConversation.value !== null
    ) {
      return null;
    }
    activeConversationId.value = created.id;
    activeConversation.value = created;
    upsertConversation(created);
    return created;
  }

  async function forkConversationById(
    id: number,
    options?: ForkConversationRequest,
  ): Promise<Conversation | null> {
    if (forking.value) return null;

    forking.value = true;
    error.value = null;
    try {
      const forked = await conversationApi.forkConversation(id, options);
      upsertConversation(forked);
      await selectConversation(forked.id);
      return forked;
    } catch (err) {
      error.value = err instanceof Error ? err.message : '分叉会话失败';
      return null;
    } finally {
      forking.value = false;
    }
  }

  async function promoteConversationById(
    id: number,
    options: PromoteConversationRequest,
  ): Promise<Conversation | null> {
    if (forking.value) return null;

    forking.value = true;
    error.value = null;
    try {
      const promoted = await conversationApi.promoteConversation(id, options);
      upsertConversation(promoted);
      await selectConversation(promoted.id);
      return promoted;
    } catch (err) {
      error.value = err instanceof Error ? err.message : '跨模式分叉会话失败';
      return null;
    } finally {
      forking.value = false;
    }
  }

  function truncateMessagesFrom(messageId: number): void {
    const idx = messages.value.findIndex((m) => m.id === messageId);
    if (idx < 0) return;
    messages.value = messages.value.slice(0, idx);
    if (activeConversation.value) {
      activeConversation.value = {
        ...activeConversation.value,
        messageCount: messages.value.length,
      };
      upsertConversation(activeConversation.value);
    }
  }

  async function deleteConversation(id: number): Promise<boolean> {
    if (deletingId.value != null) return false;
    deletingId.value = id;
    error.value = null;
    try {
      await conversationApi.deleteConversation(id);
      conversations.value = conversations.value.filter((c) => c.id !== id);
      if (activeConversationId.value === id) {
        startNewDraft('chat');
      }
      return true;
    } catch (err) {
      error.value = err instanceof Error ? err.message : '删除会话失败';
      return false;
    } finally {
      deletingId.value = null;
    }
  }

  function appendMessage(msg: ChatMessage): void {
    const idx = messages.value.findIndex((m) => m.id === msg.id);
    if (idx >= 0) {
      messages.value[idx] = msg;
    } else {
      messages.value.push(msg);
    }

    if (activeConversation.value && activeConversation.value.id === msg.conversationId) {
      activeConversation.value = {
        ...activeConversation.value,
        lastMessageAt: msg.createdAt,
        messageCount: activeConversation.value.messageCount + (idx >= 0 ? 0 : 1),
      };
      upsertConversation(activeConversation.value);
    }
  }

  function mergeCompletedTurnTelemetry(usage: UsagePayload | null): void {
    if (!usage) return;
    sessionTelemetry.value = mergeLiveTelemetry(sessionTelemetry.value, usage);
  }

  function resetState(): void {
    _selectionNonce.value += 1;
    useTurnStore().clearPersistedActiveTurn();
    conversations.value = [];
    activeConversationId.value = null;
    activeConversation.value = null;
    messages.value = [];
    sessionTelemetry.value = null;
    hasMoreMessages.value = false;
    selectedDraftMode.value = 'chat';
    loadingList.value = false;
    loadingDetail.value = false;
    loadingMoreMessages.value = false;
    forking.value = false;
    error.value = null;
    useSiteStore().resetCanvas();
    useFileArtifactStore().resetCanvas();
    usePptStore().resetCanvas();
    useSelectionStore().reset();
  }

  return {
    conversations,
    activeConversationId,
    activeConversation,
    messages,
    sessionTelemetry,
    hasMoreMessages,
    selectedDraftMode,
    loadingList,
    loadingDetail,
    loadingMoreMessages,
    forking,
    deletingId,
    error,
    selectionNonce,
    currentMode,
    isTaskMode,
    isPptMode,
    loadConversations,
    startNewDraft,
    selectConversation,
    loadOlderMessages,
    ensureConversationForSubmit,
    forkConversationById,
    promoteConversationById,
    truncateMessagesFrom,
    deleteConversation,
    appendMessage,
    mergeCompletedTurnTelemetry,
    upsertConversation,
    resetState,
  };
});
