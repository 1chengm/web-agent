import type { VisualSelectionTarget } from './selection';
import type {
  ArtifactKind,
  ArtifactStreamStatus,
  EventSourceOrigin,
  FinishReason,
  UsagePayload,
} from './sse';

export interface SelectionBlock {
  type: 'selection';
  items: VisualSelectionTarget[];
}

export interface AttachmentItem {
  artifactId: number;
  filename: string;
  contentType?: string;
  sizeBytes?: number;
}

export interface AttachmentBlock {
  type: 'attachment';
  items: AttachmentItem[];
}

export interface SenderBlock {
  type: 'sender';
  label: string;
  channel?: string;
}

export interface TextBlock {
  type: 'text';
  source?: EventSourceOrigin;
  text: string;
}

export interface ThinkingBlock {
  type: 'thinking';
  source?: EventSourceOrigin;
  text: string;
}

export interface StatusBlock {
  type: 'status';
  source?: EventSourceOrigin;
  text: string;
}

export interface ToolCallBlock {
  type: 'tool_call';
  source?: EventSourceOrigin;
  callId: string;
  name: string;
  args?: Record<string, unknown>;
  status?: 'running' | 'success' | 'error' | 'timeout' | string;
  summary?: string;
  tail?: string;
  exitCode?: number;
  costMs?: number;
}

export interface ToolResultBlock {
  type: 'tool_result';
  source?: EventSourceOrigin;
  callId: string;
  status: 'success' | 'error' | 'timeout' | string;
  summary?: string;
  tail?: string;
  exitCode?: number;
  costMs?: number;
}

export interface ArtifactBlock {
  type: 'artifact';
  artifactId: number;
  kind: ArtifactKind;
  status?: ArtifactStreamStatus | 'READY' | 'GENERATING' | 'FAILED';
  title?: string | null;
  siteId?: number | null;
  version?: number | null;
  previewUrl?: string | null;
  downloadUrl?: string | null;
  meta?: Record<string, unknown>;
}

export type MessageBlock =
  | TextBlock
  | ThinkingBlock
  | StatusBlock
  | ToolCallBlock
  | ToolResultBlock
  | ArtifactBlock
  | SelectionBlock
  | AttachmentBlock
  | SenderBlock;

export interface ChatMessage {
  id: number;
  conversationId: number;
  turnId: number | null;
  role: 'user' | 'assistant' | 'system' | 'tool';
  blocks: MessageBlock[];
  textPreview?: string | null;
  finishReason?: FinishReason | null;
  inherited?: boolean;
  usage?: UsagePayload | null;
  createdAt: string;
}

export type RenderGroup =
  | { kind: 'thinking'; key: string; source: EventSourceOrigin; text: string }
  | { kind: 'text'; key: string; source: EventSourceOrigin; text: string }
  | { kind: 'artifact'; key: string; block: ArtifactBlock }
  | {
      kind: 'activity_group';
      key: string;
      source: EventSourceOrigin;
      items: Array<StatusBlock | ToolCallBlock>;
    };

export interface SubAgentDelegationStep {
  kind: 'sub_agent';
  key: string;
  source: EventSourceOrigin;
  activator?: ToolCallBlock;
  children: ChainStep[];
}

export type ChainStep =
  | { kind: 'thinking'; key: string; source: EventSourceOrigin; text: string }
  | { kind: 'status'; key: string; source: EventSourceOrigin; text: string }
  | { kind: 'tool_call'; key: string; block: ToolCallBlock }
  | SubAgentDelegationStep;

export type RenderSegment =
  | {
      kind: 'execution_chain';
      key: string;
      steps: ChainStep[];
      totalCostMs: number;
      toolCount: number;
      subAgentCount: number;
      hasRunning: boolean;
      hasError: boolean;
    }
  | { kind: 'text'; key: string; source: EventSourceOrigin; text: string }
  | { kind: 'artifact'; key: string; block: ArtifactBlock }
  | { kind: 'inline_widget'; key: string; block: ArtifactBlock };
