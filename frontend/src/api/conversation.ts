import { apiRequest } from './client';
import type { ChannelChatScope, ChannelType } from '@/types/channel';
import type {
  Conversation,
  ConversationDetailResponse,
  CreateConversationRequest,
  ForkConversationRequest,
  PagedResult,
  PromoteConversationRequest,
  WorkspaceFileArtifact,
} from '@/types/conversation';
import type { ChatMessage } from '@/types/message';
import type { LatestArtifactDto, SiteInfo } from '@/types/site';
import type { AgentMode } from '@/types/sse';
import { normalizeMessageBlocks } from '@/utils/blocks';
import { normalizeSessionTelemetry, normalizeUsagePayload } from '@/utils/telemetry';

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function normalizeMode(rawMode: unknown): AgentMode {
  if (rawMode === 'task') return 'task';
  if (rawMode === 'ppt') return 'ppt';
  if (rawMode === 'deep_research' || rawMode === 'deep-research') return 'deep_research';
  return 'chat';
}

function normalizeWorkspaceFile(raw: unknown): WorkspaceFileArtifact | null {
  if (!isRecord(raw)) return null;
  const artifactId = Number(raw.artifactId ?? raw.id ?? 0);
  if (!Number.isFinite(artifactId) || artifactId <= 0) return null;
  const filename =
    typeof raw.filename === 'string' && raw.filename.trim().length > 0
      ? raw.filename.trim()
      : typeof raw.title === 'string' && raw.title.trim().length > 0
        ? raw.title.trim()
        : `file-${artifactId}`;
  return {
    artifactId,
    title: typeof raw.title === 'string' ? raw.title : filename,
    filename,
    sourcePath: typeof raw.sourcePath === 'string' ? raw.sourcePath : null,
    contentType: typeof raw.contentType === 'string' ? raw.contentType : null,
    sizeBytes: raw.sizeBytes != null ? Number(raw.sizeBytes) : null,
    extension: typeof raw.extension === 'string' ? raw.extension : null,
    previewMode: typeof raw.previewMode === 'string' ? raw.previewMode : null,
    description: typeof raw.description === 'string' ? raw.description : null,
    previewUrl:
      typeof raw.previewUrl === 'string' ? raw.previewUrl : `/api/artifacts/${artifactId}/raw`,
    downloadUrl:
      typeof raw.downloadUrl === 'string' ? raw.downloadUrl : `/api/artifacts/${artifactId}/download`,
    createdAt: typeof raw.createdAt === 'string' ? raw.createdAt : null,
  };
}

function normalizeChannelType(raw: unknown): ChannelType | undefined {
  if (typeof raw !== 'string') return undefined;
  const normalized = raw.trim().toLowerCase();
  if (
    normalized === 'web' ||
    normalized === 'feishu' ||
    normalized === 'qq_bot' ||
    normalized === 'telegram'
  ) {
    return normalized;
  }
  return undefined;
}

function normalizeChannelScope(raw: unknown): ChannelChatScope | undefined {
  if (typeof raw !== 'string') return undefined;
  const normalized = raw.trim().toLowerCase();
  if (normalized === 'dm' || normalized === 'group') {
    return normalized;
  }
  return undefined;
}

export function normalizeConversation(raw: unknown): Conversation {
  const obj = isRecord(raw) ? raw : {};
  const id = Number(obj.id ?? 0);
  const mode = normalizeMode(obj.mode ?? obj.agentId);
  return {
    id,
    userId: obj.userId != null ? Number(obj.userId) : undefined,
    agentId: typeof obj.agentId === 'string' ? obj.agentId : undefined,
    mode,
    parentConversationId:
      obj.parentConversationId != null ? Number(obj.parentConversationId) : null,
    forkFromMessageId:
      obj.forkFromMessageId != null ? Number(obj.forkFromMessageId) : null,
    title: typeof obj.title === 'string' && obj.title.trim().length > 0 ? obj.title : '新对话',
    sessionId: typeof obj.sessionId === 'string' ? obj.sessionId : `chat-${id}`,
    siteId: obj.siteId != null ? Number(obj.siteId) : null,
    sourceChannel: normalizeChannelType(obj.sourceChannel),
    sourceScope: normalizeChannelScope(obj.sourceScope),
    lastMessageAt:
      typeof obj.lastMessageAt === 'string'
        ? obj.lastMessageAt
        : typeof obj.updatedAt === 'string'
          ? obj.updatedAt
          : typeof obj.createdAt === 'string'
            ? obj.createdAt
            : new Date().toISOString(),
    messageCount: obj.messageCount != null ? Number(obj.messageCount) : 0,
    archived: Boolean(obj.archived),
    createdAt: typeof obj.createdAt === 'string' ? obj.createdAt : undefined,
    updatedAt: typeof obj.updatedAt === 'string' ? obj.updatedAt : undefined,
  };
}

function unwrapArray<T>(raw: unknown): T[] {
  if (Array.isArray(raw)) return raw as T[];
  if (isRecord(raw)) {
    const list = raw.items ?? raw.records ?? raw.list;
    if (Array.isArray(list)) return list as T[];
  }
  return [];
}

function normalizeMessage(raw: unknown, conversationIdFallback: number): ChatMessage {
  const obj = isRecord(raw) ? raw : {};
  const textPreview = typeof obj.textPreview === 'string' ? obj.textPreview : null;
  const blocks = normalizeMessageBlocks(obj.blocks, textPreview);

  return {
    id: Number(obj.id ?? 0),
    conversationId: Number(obj.conversationId ?? conversationIdFallback),
    turnId: obj.turnId != null ? Number(obj.turnId) : null,
    role:
      obj.role === 'user' || obj.role === 'system' || obj.role === 'tool'
        ? obj.role
        : 'assistant',
    blocks,
    textPreview,
    finishReason:
      obj.finishReason === 'stop' ||
      obj.finishReason === 'interrupted' ||
      obj.finishReason === 'error'
        ? obj.finishReason
        : null,
    inherited: Boolean(obj.inherited),
    usage: normalizeUsagePayload(obj.usage),
    createdAt:
      typeof obj.createdAt === 'string' ? obj.createdAt : new Date().toISOString(),
  };
}

export async function listConversations(
  page = 1,
  size = 30,
): Promise<PagedResult<Conversation>> {
  const raw = await apiRequest<unknown>(
    `/api/chat/conversations?page=${page}&size=${size}`,
  );
  const items = unwrapArray<unknown>(raw).map(normalizeConversation);
  const total =
    isRecord(raw) && raw.total != null ? Number(raw.total) : items.length;
  return { items, total };
}

export async function createConversation(
  payload: CreateConversationRequest,
): Promise<Conversation> {
  const raw = await apiRequest<unknown>('/api/chat/conversations', {
    method: 'POST',
    body: payload,
  });
  return normalizeConversation(raw);
}

export async function getConversationDetail(
  id: number,
): Promise<ConversationDetailResponse> {
  const raw = await apiRequest<unknown>(`/api/chat/conversations/${id}`);
  const obj = isRecord(raw) ? raw : {};
  const convRaw = isRecord(obj.conversation) ? obj.conversation : obj;
  const conversation = normalizeConversation(convRaw);
  const latestArtifact = isRecord(obj.latestArtifact)
    ? (obj.latestArtifact as unknown as LatestArtifactDto)
    : null;
  const site = isRecord(obj.site) ? (obj.site as unknown as SiteInfo) : null;
  if (site && conversation.siteId == null) {
    conversation.siteId = site.id;
  }
  const rawActiveTurn = isRecord(obj.activeTurn) ? obj.activeTurn : null;
  const parsedTurnId =
    rawActiveTurn && rawActiveTurn.turnId != null ? Number(rawActiveTurn.turnId) : null;
  const activeTurn =
    parsedTurnId != null && Number.isFinite(parsedTurnId) && parsedTurnId > 0
      ? {
          turnId: parsedTurnId,
          status:
            typeof rawActiveTurn?.status === 'string'
              ? rawActiveTurn.status
              : 'RUNNING',
        }
      : null;
  const rawWorkspaceFiles = Array.isArray(obj.workspaceFiles) ? obj.workspaceFiles : [];
  const workspaceFiles = rawWorkspaceFiles
    .map(normalizeWorkspaceFile)
    .filter((f): f is WorkspaceFileArtifact => f !== null);
  const telemetry = normalizeSessionTelemetry(obj.telemetry);
  return { conversation, latestArtifact, site, activeTurn, workspaceFiles, telemetry };
}

export async function getConversationMessages(
  id: number,
  beforeId?: number,
  limit = 50,
): Promise<PagedResult<ChatMessage>> {
  const params = new URLSearchParams();
  if (beforeId != null) params.set('beforeId', String(beforeId));
  params.set('limit', String(limit));

  const raw = await apiRequest<unknown>(
    `/api/chat/conversations/${id}/messages?${params.toString()}`,
  );
  const normalized = unwrapArray<unknown>(raw).map((m) => normalizeMessage(m, id));

  const dedup = new Map<number, ChatMessage>();
  for (const msg of normalized) {
    dedup.set(msg.id, msg);
  }
  const items = Array.from(dedup.values()).sort((a, b) => a.id - b.id);
  const hasMore =
    isRecord(raw) && typeof raw.hasMore === 'boolean'
      ? raw.hasMore
      : items.length >= limit;

  return { items, hasMore };
}

export async function forkConversation(
  id: number,
  options?: ForkConversationRequest,
): Promise<Conversation> {
  const raw = await apiRequest<unknown>(`/api/chat/conversations/${id}/fork`, {
    method: 'POST',
    body: options ?? {},
  });
  return normalizeConversation(raw);
}

export async function promoteConversation(
  id: number,
  options: PromoteConversationRequest,
): Promise<Conversation> {
  const raw = await apiRequest<unknown>(`/api/chat/conversations/${id}/promote`, {
    method: 'POST',
    body: options,
  });
  return normalizeConversation(raw);
}

export async function deleteConversation(id: number): Promise<void> {
  await apiRequest<void>(`/api/chat/conversations/${id}/delete`, {
    method: 'POST',
  });
}
