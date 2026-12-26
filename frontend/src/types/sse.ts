export type AgentMode = 'chat' | 'task' | 'ppt' | 'deep_research';

export type EventSourceOrigin = 'main' | 'task' | 'ppt-maker' | (string & {});

export type SseEventType =
  | 'turn_start'
  | 'status'
  | 'thinking_delta'
  | 'tool_start'
  | 'tool_result'
  | 'text_delta'
  | 'artifact_update'
  | 'usage'
  | 'turn_end';

export interface TurnStartPayload {
  turnId: number;
  conversationId: number;
  mode: AgentMode;
}

export interface StatusPayload {
  source?: EventSourceOrigin;
  text: string;
}

export interface ThinkingDeltaPayload {
  source?: EventSourceOrigin;
  text: string;
}

export interface ToolStartPayload {
  source?: EventSourceOrigin;
  callId: string;
  name: string;
  args?: Record<string, unknown>;
}

export interface ToolResultPayload {
  source?: EventSourceOrigin;
  callId: string;
  status: 'success' | 'error' | 'timeout' | string;
  summary?: string;
  tail?: string;
  exitCode?: number;
  costMs?: number;
}

export interface TextDeltaPayload {
  source?: EventSourceOrigin;
  text: string;
}

export type ArtifactKind =
  | 'web_app'
  | 'workspace_file'
  | 'site_dist'
  | 'site_src'
  | 'ppt'
  | 'research_report'
  | 'inline_widget'
  | (string & {});

export type ArtifactStreamStatus = 'generating' | 'ready' | 'failed';

export interface ArtifactUpdatePayload {
  artifactId: number;
  kind: ArtifactKind;
  status: ArtifactStreamStatus;
  title?: string | null;
  version?: number | null;
  previewUrl?: string | null;
  downloadUrl?: string | null;
  meta?: {
    siteId?: number;
    canPublish?: boolean;
    error?: string;
    stage?: 'outline' | 'slide_ready' | 'paused' | 'ready' | string;
    deckId?: number;
    deckStatus?: string;
    deckStage?: string;
    readyPages?: number;
    totalPages?: number;
    slide?: Record<string, unknown>;
    slideCount?: number;
    themeId?: string;
    revision?: number;
    exportPassed?: boolean;
    errorMsg?: string;
    filename?: string;
    sourcePath?: string;
    contentType?: string;
    sizeBytes?: number;
    extension?: string;
    previewMode?: string;
    description?: string;
    [key: string]: unknown;
  };
}

export interface UsageSlotDetail {
  prompt: number;
  completion: number;
}

export interface ContextBreakdown {
  systemTokens: number;
  toolsTokens: number;
  messageTokens: number;
}

export interface ContextUsage {
  usedTokens: number;
  contextWindow: number;
  breakdown?: ContextBreakdown | null;
}

export interface TurnStatsPayload {
  steps: number;
  llmMs: number;
  toolMs: number;
  ttftMs: number;
  ttftSteps: number;
  decodeMs: number;
  decodeTokens: number;
}

export interface UsagePayload {
  promptTokens: number;
  completionTokens: number;
  cachedTokens?: number;
  cacheCreationTokens?: number;
  reasoningTokens?: number;
  elapsedMs: number;
  stepCount?: number;
  llmMs?: number;
  toolMs?: number;
  turnStats?: TurnStatsPayload | null;
  context?: ContextUsage | null;
  detail?: Record<string, UsageSlotDetail>;
}

export type FinishReason = 'stop' | 'interrupted' | 'error';

export interface TurnEndPayload {
  messageId: number;
  finishReason: FinishReason;
}

export type SseFrame =
  | { id: string; seq: number | null; type: 'turn_start'; data: TurnStartPayload }
  | { id: string; seq: number | null; type: 'status'; data: StatusPayload }
  | { id: string; seq: number | null; type: 'thinking_delta'; data: ThinkingDeltaPayload }
  | { id: string; seq: number | null; type: 'tool_start'; data: ToolStartPayload }
  | { id: string; seq: number | null; type: 'tool_result'; data: ToolResultPayload }
  | { id: string; seq: number | null; type: 'text_delta'; data: TextDeltaPayload }
  | { id: string; seq: number | null; type: 'artifact_update'; data: ArtifactUpdatePayload }
  | { id: string; seq: number | null; type: 'usage'; data: UsagePayload }
  | { id: string; seq: number | null; type: 'turn_end'; data: TurnEndPayload };

export type SseConnectionState =
  | 'idle'
  | 'connecting'
  | 'open'
  | 'reconnecting'
  | 'closed'
  | 'error';
