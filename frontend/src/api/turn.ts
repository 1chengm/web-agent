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
  selections?: VisualSelectionTarget[];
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

  if (attachmentIds && attachmentIds.length > 0) {
    body.attachmentIds = attachmentIds;
  }
  if (selections && selections.length > 0) {
    body.selections = selections;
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
): Promise<StartTurnResponse> {
  const body: Record<string, unknown> = { conversationId, content };
  if (messageId != null && messageId > 0) {
    body.messageId = messageId;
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
