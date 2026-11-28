import { apiRequest } from './client';

export interface StartTurnResponse {
  turnId: number;
}

export interface StopTurnResponse {
  turnId: number;
  status: string;
}

export async function startTurn(
  conversationId: number,
  content: string,
  attachmentIds?: number[],
): Promise<StartTurnResponse> {
  const body: Record<string, unknown> = { conversationId, content };
  if (attachmentIds && attachmentIds.length > 0) {
    body.attachmentIds = attachmentIds;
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
