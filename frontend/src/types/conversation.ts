import type { ChannelChatScope, ChannelType } from './channel';
import type { AgentMode, ContextUsage } from './sse';
import type { LatestArtifactDto, SiteInfo } from './site';

export interface Conversation {
  id: number;
  userId?: number;
  agentId?: string;
  mode: AgentMode;
  parentConversationId: number | null;
  forkFromMessageId: number | null;
  title: string;
  sessionId: string;
  siteId?: number | null;
  sourceChannel?: ChannelType;
  sourceScope?: ChannelChatScope;
  lastMessageAt: string;
  messageCount: number;
  archived?: boolean;
  createdAt?: string;
  updatedAt?: string;
}

export interface WorkspaceFileArtifact {
  artifactId: number;
  title?: string | null;
  filename: string;
  sourcePath?: string | null;
  contentType?: string | null;
  sizeBytes?: number | null;
  extension?: string | null;
  previewMode?: string | null;
  description?: string | null;
  previewUrl?: string | null;
  downloadUrl?: string | null;
  createdAt?: string | null;
}

export interface CreateConversationRequest {
  mode: 'chat' | 'task' | 'ppt';
  title?: string;
}

export interface ForkConversationRequest {
  forkFromMessageId?: number;
}

export interface PromoteConversationRequest {
  targetMode: 'task' | 'ppt';
  forkFromMessageId?: number;
}

export interface ActiveTurnSummary {
  turnId: number;
  status: string;
}

export interface SessionTelemetry {
  turns: number;
  steps: number;
  llmMs: number;
  toolMs: number;
  ttftMs: number;
  ttftSteps: number;
  decodeMs: number;
  decodeTokens: number;
  totalTokens: number;
  uncachedInputTokens: number;
  cacheReadTokens: number;
  cacheWriteTokens: number;
  outputTokens: number;
  reasoningTokens: number;
  context: ContextUsage | null;
}

export interface UsageBucket {
  totalTokens: number;
  uncachedInputTokens: number;
  cacheReadTokens: number;
  cacheWriteTokens: number;
  outputTokens: number;
  reasoningTokens: number;
  turnCount: number;
  stepCount: number;
}

export interface DailyUsagePoint extends UsageBucket {
  date: string;
}

export interface UserDailyUsage {
  days: number;
  today: UsageBucket;
  summary: UsageBucket;
  daily: DailyUsagePoint[];
}

export interface ConversationDetailResponse {
  conversation: Conversation;
  latestArtifact: LatestArtifactDto | null;
  site: SiteInfo | null;
  activeTurn: ActiveTurnSummary | null;
  workspaceFiles: WorkspaceFileArtifact[];
  telemetry: SessionTelemetry | null;
}

export interface PagedResult<T> {
  items: T[];
  total?: number;
  hasMore?: boolean;
}
