import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import { ApiError } from '@/api/client';
import { TurnSseClient } from '@/api/sse';
import * as turnApi from '@/api/turn';
import type {
  ArtifactBlock,
  ChatMessage,
  MessageBlock,
  ToolCallBlock,
} from '@/types/message';
import type {
  EventSourceOrigin,
  FinishReason,
  SseConnectionState,
  SseFrame,
  UsagePayload,
} from '@/types/sse';
import { parseSiteIdFromUrl, parseVersionFromUrl } from '@/utils/blocks';
import { useAuthStore } from './auth';
import { useConversationStore } from './conversation';
import { useFileArtifactStore } from './fileArtifact';
import { PLATFORM_MODEL_REF, useModelStore } from './model';
import { usePptStore } from './ppt';
import { useSiteStore } from './site';

export type TurnStatus =
  | 'IDLE'
  | 'SUBMITTING'
  | 'RUNNING'
  | 'STOPPING'
  | 'DONE'
  | 'STOPPED'
  | 'ERROR';

export const useTurnStore = defineStore('turn', () => {
  const activeTurnId = ref<number | null>(null);
  const activeConversationId = ref<number | null>(null);
  const turnStatus = ref<TurnStatus>('IDLE');
  const connectionState = ref<SseConnectionState>('idle');
  const lastSeq = ref(0);
  const liveStatus = ref<{ source: EventSourceOrigin; text: string } | null>(null);
  const streamingBlocks = ref<MessageBlock[]>([]);
  const streamingUsage = ref<UsagePayload | null>(null);
  const errorMessage = ref<string | null>(null);
  const errorStatus = ref<number | null>(null);

  const THINKING_STORAGE_KEY = 'wa:enable-thinking';
  const WEB_SEARCH_STORAGE_KEY = 'wa:enable-web-search';

  function readStoredBool(key: string, fallback: boolean): boolean {
    try {
      const raw = localStorage.getItem(key);
      if (raw === 'true') return true;
      if (raw === 'false') return false;
    } catch {
      // Ignore storage errors
    }
    return fallback;
  }

  function writeStoredBool(key: string, value: boolean): void {
    try {
      localStorage.setItem(key, value ? 'true' : 'false');
    } catch {
      // Ignore storage errors
    }
  }

  const enableThinking = ref<boolean>(readStoredBool(THINKING_STORAGE_KEY, true));
  const enableWebSearch = ref<boolean>(readStoredBool(WEB_SEARCH_STORAGE_KEY, true));

  function setEnableThinking(value: boolean): void {
    enableThinking.value = value;
    writeStoredBool(THINKING_STORAGE_KEY, value);
  }

  function toggleThinking(): void {
    setEnableThinking(!enableThinking.value);
  }

  function setEnableWebSearch(value: boolean): void {
    enableWebSearch.value = value;
    writeStoredBool(WEB_SEARCH_STORAGE_KEY, value);
  }

  function toggleWebSearch(): void {
    setEnableWebSearch(!enableWebSearch.value);
  }

  let sseClient: TurnSseClient | null = null;
  let lastOptimisticId = 0;
  let streamEpoch = 0;

  const ACTIVE_TURN_STORAGE_KEY = 'wa:active-turn';

  function persistActiveTurn(conversationId: number, turnId: number): void {
    try {
      sessionStorage.setItem(
        ACTIVE_TURN_STORAGE_KEY,
        JSON.stringify({ conversationId, turnId }),
      );
    } catch {
      // Ignore storage errors
    }
  }

  function clearPersistedActiveTurn(turnId?: number | null): void {
    try {
      if (turnId == null) {
        sessionStorage.removeItem(ACTIVE_TURN_STORAGE_KEY);
        return;
      }
      const raw = sessionStorage.getItem(ACTIVE_TURN_STORAGE_KEY);
      if (!raw) return;
      const parsed = JSON.parse(raw) as { turnId?: number };
      if (parsed.turnId === turnId) {
        sessionStorage.removeItem(ACTIVE_TURN_STORAGE_KEY);
      }
    } catch {
      // Ignore storage errors
    }
  }

  function getPersistedActiveTurnId(conversationId: number): number | null {
    try {
      const raw = sessionStorage.getItem(ACTIVE_TURN_STORAGE_KEY);
      if (!raw) return null;
      const parsed = JSON.parse(raw) as { conversationId?: number; turnId?: number };
      if (
        parsed.conversationId === conversationId &&
        typeof parsed.turnId === 'number' &&
        parsed.turnId > 0
      ) {
        return parsed.turnId;
      }
    } catch {
      // Ignore storage errors
    }
    return null;
  }

  function nextOptimisticMessageId(): number {
    const candidate = -Date.now();
    lastOptimisticId = candidate < lastOptimisticId ? candidate : lastOptimisticId - 1;
    return lastOptimisticId;
  }

  const isRunning = computed(
    () =>
      turnStatus.value === 'SUBMITTING' ||
      turnStatus.value === 'RUNNING' ||
      turnStatus.value === 'STOPPING',
  );

  function ensureClient(): TurnSseClient {
    if (!sseClient) {
      sseClient = new TurnSseClient({
        onFrame: handleFrame,
        onStateChange: (state) => {
          connectionState.value = state;
        },
        onError: (msg) => {
          errorMessage.value = msg;
        },
      });
    }
    return sseClient;
  }

  function detachStream(): void {
    streamEpoch += 1;
    if (sseClient) {
      sseClient.close();
      sseClient = null;
    }
    activeTurnId.value = null;
    activeConversationId.value = null;
    turnStatus.value = 'IDLE';
    connectionState.value = 'idle';
    lastSeq.value = 0;
    liveStatus.value = null;
    streamingBlocks.value = [];
    streamingUsage.value = null;
    errorMessage.value = null;
    errorStatus.value = null;
  }

  function finalizePartialMessage(
    messageId: number,
    finishReason: FinishReason,
  ): void {
    const convId = activeConversationId.value;
    if (convId == null) return;

    const blocksSnapshot = streamingBlocks.value.map((b) => ({ ...b }));
    if (blocksSnapshot.length === 0 && finishReason === 'stop') {
      return;
    }

    const textPreview = blocksSnapshot
      .filter((b) => b.type === 'text')
      .map((b) => (b as { text: string }).text)
      .join('')
      .slice(0, 500);

    const finalized: ChatMessage = {
      id: messageId,
      conversationId: convId,
      turnId: activeTurnId.value,
      role: 'assistant',
      blocks: blocksSnapshot,
      textPreview: textPreview || null,
      finishReason,
      usage: streamingUsage.value,
      createdAt: new Date().toISOString(),
    };

    useConversationStore().appendMessage(finalized);
  }

  function handleFrame(frame: SseFrame): void {
    if (frame.seq != null && frame.seq > lastSeq.value) {
      lastSeq.value = frame.seq;
    }

    switch (frame.type) {
      case 'turn_start': {
        activeTurnId.value = frame.data.turnId;
        activeConversationId.value = frame.data.conversationId;
        turnStatus.value = 'RUNNING';
        break;
      }

      case 'status': {
        const source = frame.data.source ?? 'main';
        liveStatus.value = { source, text: frame.data.text };
        const last = streamingBlocks.value[streamingBlocks.value.length - 1];
        if (
          !(
            last &&
            last.type === 'status' &&
            (last.source ?? 'main') === source &&
            last.text === frame.data.text
          )
        ) {
          streamingBlocks.value.push({
            type: 'status',
            source,
            text: frame.data.text,
          });
        }
        break;
      }

      case 'thinking_delta': {
        const source = frame.data.source ?? 'main';
        const last = streamingBlocks.value[streamingBlocks.value.length - 1];
        if (last && last.type === 'thinking' && (last.source ?? 'main') === source) {
          last.text += frame.data.text;
        } else {
          streamingBlocks.value.push({
            type: 'thinking',
            source,
            text: frame.data.text,
          });
        }
        break;
      }

      case 'tool_start': {
        const source = frame.data.source ?? 'main';
        streamingBlocks.value.push({
          type: 'tool_call',
          source,
          callId: frame.data.callId,
          name: frame.data.name,
          args: frame.data.args,
          status: 'running',
        });
        break;
      }

      case 'tool_result': {
        const source = frame.data.source ?? 'main';
        let target: ToolCallBlock | undefined;

        if (frame.data.callId) {
          for (let i = streamingBlocks.value.length - 1; i >= 0; i -= 1) {
            const blk = streamingBlocks.value[i];
            if (blk.type === 'tool_call' && blk.callId === frame.data.callId) {
              target = blk;
              break;
            }
          }
        }

        if (!target) {
          for (let i = streamingBlocks.value.length - 1; i >= 0; i -= 1) {
            const blk = streamingBlocks.value[i];
            if (
              blk.type === 'tool_call' &&
              blk.status === 'running' &&
              (blk.source ?? 'main') === source
            ) {
              target = blk;
              break;
            }
          }
        }

        if (target) {
          target.status = frame.data.status;
          if (frame.data.summary !== undefined) target.summary = frame.data.summary;
          if (frame.data.tail !== undefined) target.tail = frame.data.tail;
          if (frame.data.exitCode !== undefined) target.exitCode = frame.data.exitCode;
          if (frame.data.costMs !== undefined) target.costMs = frame.data.costMs;
        } else {
          streamingBlocks.value.push({
            type: 'tool_call',
            source,
            callId: frame.data.callId,
            name: 'tool',
            status: frame.data.status,
            summary: frame.data.summary,
            tail: frame.data.tail,
            exitCode: frame.data.exitCode,
            costMs: frame.data.costMs,
          });
        }
        break;
      }

      case 'text_delta': {
        const source = frame.data.source ?? 'main';
        const last = streamingBlocks.value[streamingBlocks.value.length - 1];
        if (last && last.type === 'text' && (last.source ?? 'main') === source) {
          last.text += frame.data.text;
        } else {
          streamingBlocks.value.push({
            type: 'text',
            source,
            text: frame.data.text,
          });
        }
        break;
      }

      case 'artifact_update': {
        const data = frame.data;
        const siteId =
          data.meta?.siteId ?? parseSiteIdFromUrl(data.previewUrl) ?? null;
        const version =
          data.version ?? parseVersionFromUrl(data.previewUrl) ?? null;

        const existingIdx = streamingBlocks.value.findIndex(
          (b) => b.type === 'artifact' && b.artifactId === data.artifactId,
        );

        const nextBlock: ArtifactBlock = {
          type: 'artifact',
          artifactId: data.artifactId,
          kind: data.kind,
          status: data.status,
          title: data.title ?? null,
          siteId,
          version,
          previewUrl: data.previewUrl ?? null,
          downloadUrl: data.downloadUrl ?? null,
          meta: data.meta,
        };

        if (existingIdx >= 0) {
          streamingBlocks.value[existingIdx] = nextBlock;
        } else {
          streamingBlocks.value.push(nextBlock);
        }

        if (data.kind === 'web_app' && data.status === 'ready') {
          const authStore = useAuthStore();
          useSiteStore().onArtifactReady(data, authStore.user?.id ?? null);
          useFileArtifactStore().setPreferredTaskView('web_app');
        } else if (data.kind === 'workspace_file' && data.status === 'ready') {
          useFileArtifactStore().onArtifactReady(data);
        } else if (data.kind === 'ppt') {
          usePptStore().onArtifactUpdate(data, activeConversationId.value);
        }
        break;
      }

      case 'usage': {
        streamingUsage.value = frame.data;
        break;
      }

      case 'turn_end': {
        const reason = frame.data.finishReason;
        turnStatus.value =
          reason === 'interrupted'
            ? 'STOPPED'
            : reason === 'error'
              ? 'ERROR'
              : 'DONE';
        clearPersistedActiveTurn(activeTurnId.value);
        const completedUsage = streamingUsage.value;
        finalizePartialMessage(frame.data.messageId || Date.now(), reason);
        useConversationStore().mergeCompletedTurnTelemetry(completedUsage);
        activeTurnId.value = null;
        liveStatus.value = null;
        streamingBlocks.value = [];
        streamingUsage.value = null;
        void useModelStore().loadQuota(true);
        break;
      }
    }
  }

  async function submitTurn(
    conversationId: number,
    content: string,
    attachmentIdsOrOptions?: number[] | turnApi.StartTurnOptions,
  ): Promise<boolean> {
    if (isRunning.value) return false;

    const attachmentIds = Array.isArray(attachmentIdsOrOptions)
      ? attachmentIdsOrOptions
      : attachmentIdsOrOptions?.attachmentIds;
    const attachments = Array.isArray(attachmentIdsOrOptions)
      ? undefined
      : attachmentIdsOrOptions?.attachments;
    const selections = Array.isArray(attachmentIdsOrOptions)
      ? undefined
      : attachmentIdsOrOptions?.selections;
    const reqThinking = Array.isArray(attachmentIdsOrOptions)
      ? enableThinking.value
      : (attachmentIdsOrOptions?.enableThinking ?? enableThinking.value);
    const reqWebSearch = Array.isArray(attachmentIdsOrOptions)
      ? enableWebSearch.value
      : (attachmentIdsOrOptions?.enableWebSearch ?? enableWebSearch.value);

    streamEpoch += 1;
    const capturedEpoch = streamEpoch;
    turnStatus.value = 'SUBMITTING';
    errorMessage.value = null;
    errorStatus.value = null;
    streamingBlocks.value = [];
    streamingUsage.value = null;
    liveStatus.value = null;
    lastSeq.value = 0;

    try {
      const selectedModelRef = useModelStore().selectedModelRef;
      const res = await turnApi.startTurn(conversationId, content, {
        attachmentIds,
        selections,
        enableThinking: reqThinking,
        enableWebSearch: reqWebSearch,
        ...(selectedModelRef && selectedModelRef !== PLATFORM_MODEL_REF
          ? { modelRef: selectedModelRef }
          : {}),
      });
      if (streamEpoch !== capturedEpoch) return false;
      const userBlocks: MessageBlock[] = [];
      if (attachments && attachments.length > 0) {
        userBlocks.push({
          type: 'attachment',
          items: attachments.map((item) => ({ ...item })),
        });
      }
      if (selections && selections.length > 0) {
        userBlocks.push({
          type: 'selection',
          items: selections.map((item) => ({ ...item })),
        });
      }
      userBlocks.push({ type: 'text', source: 'main', text: content });

      const userMessage: ChatMessage = {
        id: nextOptimisticMessageId(),
        conversationId,
        turnId: res.turnId,
        role: 'user',
        blocks: userBlocks,
        textPreview: content.slice(0, 500),
        createdAt: new Date().toISOString(),
      };
      useConversationStore().appendMessage(userMessage);

      activeTurnId.value = res.turnId;
      activeConversationId.value = conversationId;
      turnStatus.value = 'RUNNING';
      persistActiveTurn(conversationId, res.turnId);

      ensureClient().start(res.turnId, 0);
      return true;
    } catch (err) {
      if (streamEpoch !== capturedEpoch) return false;
      turnStatus.value = 'ERROR';
      errorStatus.value = err instanceof ApiError ? err.status : null;
      if (err instanceof ApiError && err.status === 409) {
        errorMessage.value =
          err.message || '当前会话已有正在运行的任务，请等待完成或先停止当前任务。';
      } else {
        errorMessage.value =
          err instanceof Error ? err.message : '发送消息失败，请稍后重试。';
      }
      return false;
    }
  }

  async function editLastTurn(
    conversationId: number,
    content: string,
    messageId?: number,
  ): Promise<boolean> {
    if (isRunning.value) return false;

    streamEpoch += 1;
    const capturedEpoch = streamEpoch;
    turnStatus.value = 'SUBMITTING';
    errorMessage.value = null;
    errorStatus.value = null;
    streamingBlocks.value = [];
    streamingUsage.value = null;
    liveStatus.value = null;
    lastSeq.value = 0;

    try {
      const serverMessageId = messageId != null && messageId > 0 ? messageId : undefined;
      const convStore = useConversationStore();
      const targetUserMsg =
        messageId != null
          ? convStore.messages.find((m) => m.id === messageId)
          : [...convStore.messages].reverse().find((m) => m.role === 'user');
      const preservedPrefixBlocks: MessageBlock[] = (targetUserMsg?.blocks ?? [])
        .filter((b) => b.type === 'attachment' || b.type === 'selection')
        .map((b) => ({ ...b }));

      const selectedModelRef = useModelStore().selectedModelRef;
      const res = await turnApi.editLastTurn(conversationId, content, serverMessageId, {
        enableThinking: enableThinking.value,
        enableWebSearch: enableWebSearch.value,
        ...(selectedModelRef && selectedModelRef !== PLATFORM_MODEL_REF
          ? { modelRef: selectedModelRef }
          : {}),
      });
      if (streamEpoch !== capturedEpoch) return false;

      if (messageId != null) {
        convStore.truncateMessagesFrom(messageId);
      } else {
        for (let i = convStore.messages.length - 1; i >= 0; i -= 1) {
          if (convStore.messages[i].role === 'user') {
            convStore.truncateMessagesFrom(convStore.messages[i].id);
            break;
          }
        }
      }

      const editedUserMessage: ChatMessage = {
        id: nextOptimisticMessageId(),
        conversationId,
        turnId: res.turnId,
        role: 'user',
        blocks: [...preservedPrefixBlocks, { type: 'text', source: 'main', text: content }],
        textPreview: content.slice(0, 500),
        inherited: false,
        createdAt: new Date().toISOString(),
      };
      convStore.appendMessage(editedUserMessage);

      activeTurnId.value = res.turnId;
      activeConversationId.value = conversationId;
      turnStatus.value = 'RUNNING';
      persistActiveTurn(conversationId, res.turnId);

      ensureClient().start(res.turnId, 0);
      return true;
    } catch (err) {
      if (streamEpoch !== capturedEpoch) return false;
      turnStatus.value = 'ERROR';
      errorStatus.value = err instanceof ApiError ? err.status : null;
      if (err instanceof ApiError && err.status === 409) {
        errorMessage.value =
          err.message || '当前会话已有正在运行的任务，请等待完成或先停止当前任务。';
      } else {
        errorMessage.value =
          err instanceof Error ? err.message : '编辑并重新回答失败，请稍后重试。';
      }
      return false;
    }
  }

  function resumeTurn(
    turnId: number,
    conversationId: number,
    afterSeq = 0,
  ): void {
    streamEpoch += 1;
    activeTurnId.value = turnId;
    activeConversationId.value = conversationId;
    turnStatus.value = 'RUNNING';
    errorMessage.value = null;
    if (afterSeq <= 0) {
      streamingBlocks.value = [];
      streamingUsage.value = null;
      liveStatus.value = null;
    }
    lastSeq.value = afterSeq;
    persistActiveTurn(conversationId, turnId);
    ensureClient().start(turnId, afterSeq);
  }

  function ensureLiveConnection(): void {
    if (activeTurnId.value == null) return;
    if (connectionState.value === 'error' || connectionState.value === 'reconnecting') {
      retryStream();
    }
  }

  async function stopActiveTurn(): Promise<void> {
    const turnId = activeTurnId.value;
    if (turnId == null) return;
    const capturedEpoch = streamEpoch;

    turnStatus.value = 'STOPPING';
    if (sseClient) {
      sseClient.close();
    }
    try {
      await turnApi.stopTurn(turnId);
    } catch (err) {
      if (streamEpoch === capturedEpoch && activeTurnId.value === turnId) {
        errorMessage.value =
          err instanceof Error ? err.message : '停止任务失败';
      }
    } finally {
      if (streamEpoch === capturedEpoch && activeTurnId.value === turnId) {
        if (sseClient) {
          sseClient.close();
        }
        if (turnStatus.value === 'STOPPING' || turnStatus.value === 'RUNNING') {
          clearPersistedActiveTurn(turnId);
          turnStatus.value = 'STOPPED';
          if (streamingBlocks.value.length > 0) {
            finalizePartialMessage(nextOptimisticMessageId(), 'interrupted');
          }
          useConversationStore().mergeCompletedTurnTelemetry(streamingUsage.value);
          activeTurnId.value = null;
          liveStatus.value = null;
          streamingBlocks.value = [];
          streamingUsage.value = null;
        }
      }
    }
  }

  function retryStream(): void {
    if (activeTurnId.value == null) return;
    errorMessage.value = null;
    ensureClient().retry();
  }

  return {
    activeTurnId,
    activeConversationId,
    turnStatus,
    connectionState,
    lastSeq,
    liveStatus,
    streamingBlocks,
    streamingUsage,
    errorMessage,
    errorStatus,
    enableThinking,
    enableWebSearch,
    setEnableThinking,
    toggleThinking,
    setEnableWebSearch,
    toggleWebSearch,
    isRunning,
    submitTurn,
    editLastTurn,
    resumeTurn,
    ensureLiveConnection,
    stopActiveTurn,
    retryStream,
    handleFrame,
    detachStream,
    getPersistedActiveTurnId,
    clearPersistedActiveTurn,
  };
});
