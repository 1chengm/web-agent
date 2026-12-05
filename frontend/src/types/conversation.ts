import type { ChannelChatScope, ChannelType } from './channel';
import type { AgentMode } from './sse';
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

export interface CreateConversationRequest {
  mode: 'chat' | 'web_app' | 'ppt';
  title?: string;
}

export interface ForkConversationRequest {
  forkFromMessageId?: number;
}

export interface PromoteConversationRequest {
  targetMode: 'web_app' | 'ppt';
  forkFromMessageId?: number;
}

export interface ActiveTurnSummary {
  turnId: number;
  status: string;
}

export interface ConversationDetailResponse {
  conversation: Conversation;
  latestArtifact: LatestArtifactDto | null;
  site: SiteInfo | null;
  activeTurn: ActiveTurnSummary | null;
}

export interface PagedResult<T> {
  items: T[];
  total?: number;
  hasMore?: boolean;
}
