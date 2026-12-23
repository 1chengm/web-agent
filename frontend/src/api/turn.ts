import type { AttachmentItem } from '@/types/message';
import type { VisualSelectionTarget } from '@/types/selection';
import { apiRequest } from './client';

export interface StartTurnResponse {
  turnId: number;
}

export interface StopTurnResponse {
  turnId: number;
  status: string;
}

export interface StartTurnOptions {
  attachmentIds?: number[];
  attachments?: AttachmentItem[];
  selections?: VisualSelectionTarget[];
  enableThinking?: boolean;
  enableWebSearch?: boolean;
  modelRef?: string;
}

export async function startTurn(
  conversationId: number,
  content: string,
  attachmentIdsOrOptions?: number[] | StartTurnOptions,
): Promise<StartTurnResponse> {
  const body: Record<string, unknown> = { conversationId, content };
  const attachmentIds = Array.isArray(attachmentIdsOrOptions)
    ? attachmentIdsOrOptions
    : attachmentIdsOrOptions?.attachmentIds;
  const selections = Array.isArray(attachmentIdsOrOptions)
    ? undefined
    : attachmentIdsOrOptions?.selections;
  const enableThinking = Array.isArray(attachmentIdsOrOptions)
    ? undefined
    : attachmentIdsOrOptions?.enableThinking;
  const enableWebSearch = Array.isArray(attachmentIdsOrOptions)
    ? undefined
    : attachmentIdsOrOptions?.enableWebSearch;
  const modelRef = Array.isArray(attachmentIdsOrOptions)
    ? undefined
    : attachmentIdsOrOptions?.modelRef;

  if (attachmentIds && attachmentIds.length > 0) {
    body.attachmentIds = attachmentIds;
  }
  if (selections && selections.length > 0) {
    body.selections = selections;
  }
  if (typeof enableThinking === 'boolean') {
    body.enableThinking = enableThinking;
  }
  if (typeof enableWebSearch === 'boolean') {
    body.enableWebSearch = enableWebSearch;
  }
  if (typeof modelRef === 'string' && modelRef.trim().length > 0) {
    body.modelRef = modelRef.trim();
  }
  const raw = await apiRequest<Record<string, unknown>>('/api/chat/turns', {
    method: 'POST',
    body,
  });
  return {
    turnId: Number(raw.turnId ?? raw.id),
  };
}

export async function editLastTurn(
  conversationId: number,
  content: string,
  messageId?: number,
  options?: { enableThinking?: boolean; enableWebSearch?: boolean; modelRef?: string },
): Promise<StartTurnResponse> {
  const body: Record<string, unknown> = { conversationId, content };
  if (messageId != null && messageId > 0) {
    body.messageId = messageId;
  }
  if (typeof options?.enableThinking === 'boolean') {
    body.enableThinking = options.enableThinking;
  }
  if (typeof options?.enableWebSearch === 'boolean') {
    body.enableWebSearch = options.enableWebSearch;
  }
  if (typeof options?.modelRef === 'string' && options.modelRef.trim().length > 0) {
    body.modelRef = options.modelRef.trim();
  }
  const raw = await apiRequest<Record<string, unknown>>('/api/chat/turns/edit-last', {
    method: 'POST',
    body,
  });
  return {
    turnId: Number(raw.turnId ?? raw.id),
  };
}

export async function stopTurn(turnId: number): Promise<StopTurnResponse> {
  const raw = await apiRequest<Record<string, unknown>>(
    `/api/chat/turns/${turnId}/stop`,
    { method: 'POST' },
  );
  return {
    turnId: Number(raw.turnId ?? turnId),
    status: typeof raw.status === 'string' ? raw.status : 'STOPPED',
  };
}
