import type {
  SseConnectionState,
  SseEventType,
  SseFrame,
} from '@/types/sse';

export const SSE_EVENT_TYPES: readonly SseEventType[] = [
  'turn_start',
  'status',
  'thinking_delta',
  'tool_start',
  'tool_result',
  'text_delta',
  'artifact_update',
  'usage',
  'turn_end',
] as const;

export interface TurnSseClientOptions {
  maxRetries?: number;
  baseDelayMs?: number;
  maxDelayMs?: number;
  onFrame: (frame: SseFrame) => void;
  onStateChange?: (state: SseConnectionState) => void;
  onError?: (message: string) => void;
}

export function buildSseUrl(turnId: number, afterSeq = 0): string {
  const base = `/api/chat/turns/${turnId}/events`;
  return afterSeq > 0 ? `${base}?after=${afterSeq}` : base;
}

function parseNonNegativeSeq(value: unknown): number | null {
  if (typeof value === 'number' && Number.isInteger(value) && value >= 0) {
    return value;
  }
  if (typeof value === 'string' && /^\d+$/.test(value.trim())) {
    return Number(value.trim());
  }
  return null;
}

function isSseEventType(value: unknown): value is SseEventType {
  return typeof value === 'string' && (SSE_EVENT_TYPES as readonly string[]).includes(value);
}

export function parseSseEvent(
  eventType: string,
  rawData: string,
  lastEventId?: string,
): SseFrame | null {
  if (!rawData || rawData.trim().length === 0) return null;

  let parsed: unknown;
  try {
    parsed = JSON.parse(rawData);
  } catch {
    return null;
  }

  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return null;
  const obj = parsed as Record<string, unknown>;

  const isNamedSseEvent = eventType !== 'message' && isSseEventType(eventType);
  const hasEnvelope = isSseEventType(obj.type) && 'data' in obj;
  const resolvedType = isNamedSseEvent
    ? eventType
    : isSseEventType(obj.type)
      ? obj.type
      : null;

  if (!resolvedType) return null;

  const payload =
    hasEnvelope &&
    (!isNamedSseEvent || obj.type === eventType) &&
    obj.data &&
    typeof obj.data === 'object'
      ? obj.data
      : obj;

  const payloadObj = payload as Record<string, unknown>;
  const seq =
    parseNonNegativeSeq(lastEventId) ??
    parseNonNegativeSeq(obj.seq) ??
    parseNonNegativeSeq(obj.id) ??
    parseNonNegativeSeq(payloadObj.seq);

  const id =
    (lastEventId && lastEventId.trim()) ||
    (obj.id != null ? String(obj.id) : seq != null ? String(seq) : '');

  return {
    id,
    seq,
    type: resolvedType,
    data: payload as SseFrame['data'],
  } as SseFrame;
}

export class TurnSseClient {
  private readonly options: Required<
    Pick<TurnSseClientOptions, 'maxRetries' | 'baseDelayMs' | 'maxDelayMs'>
  > &
    TurnSseClientOptions;

  private es: EventSource | null = null;
  private turnId: number | null = null;
  private lastSeq = -1;
  private attempt = 0;
  private reconnectTimer: ReturnType<typeof setTimeout> | null = null;
  private closedByClient = false;
  private turnEnded = false;
  private state: SseConnectionState = 'idle';

  constructor(options: TurnSseClientOptions) {
    this.options = {
      maxRetries: 8,
      baseDelayMs: 1000,
      maxDelayMs: 15000,
      ...options,
    };
  }

  get currentState(): SseConnectionState {
    return this.state;
  }

  get currentLastSeq(): number {
    return this.lastSeq > 0 ? this.lastSeq : 0;
  }

  start(turnId: number, initialAfterSeq = 0): void {
    this.close();
    this.turnId = turnId;
    this.lastSeq = initialAfterSeq > 0 ? initialAfterSeq : -1;
    this.attempt = 0;
    this.closedByClient = false;
    this.turnEnded = false;
    this.openConnection('connecting');
  }

  retry(): void {
    if (this.turnId == null || this.turnEnded) return;
    this.clearReconnectTimer();
    this.attempt = 0;
    this.closedByClient = false;
    this.openConnection('connecting');
  }

  close(): void {
    this.closedByClient = true;
    this.clearReconnectTimer();
    if (this.es) {
      this.es.close();
      this.es = null;
    }
    if (this.state !== 'idle' && this.state !== 'closed') {
      this.setState('closed');
    }
  }

  private setState(next: SseConnectionState): void {
    if (this.state !== next) {
      this.state = next;
      this.options.onStateChange?.(next);
    }
  }

  private clearReconnectTimer(): void {
    if (this.reconnectTimer !== null) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
  }

  private openConnection(initialState: 'connecting' | 'reconnecting'): void {
    if (this.turnId == null || this.closedByClient || this.turnEnded) return;

    this.clearReconnectTimer();
    if (this.es) {
      this.es.close();
      this.es = null;
    }

    this.setState(initialState);
    const afterParam = this.lastSeq > 0 ? this.lastSeq : 0;
    const url = buildSseUrl(this.turnId, afterParam);
    const es = new EventSource(url, { withCredentials: true });
    this.es = es;

    es.onopen = () => {
      if (this.es !== es || this.closedByClient || this.turnEnded) return;
      this.attempt = 0;
      this.setState('open');
    };

    const handleIncoming = (event: MessageEvent<string>, eventType: string) => {
      if (this.es !== es || this.closedByClient || this.turnEnded) return;

      const frame = parseSseEvent(eventType, event.data, event.lastEventId);
      if (!frame) return;

      if (frame.seq !== null) {
        if (frame.seq <= this.lastSeq) {
          return;
        }
        this.lastSeq = frame.seq;
      }

      this.options.onFrame(frame);

      if (frame.type === 'turn_end') {
        this.turnEnded = true;
        this.clearReconnectTimer();
        es.close();
        this.es = null;
        this.setState('closed');
      }
    };

    es.onmessage = (event) => {
      handleIncoming(event as MessageEvent<string>, 'message');
    };

    for (const type of SSE_EVENT_TYPES) {
      es.addEventListener(type, (event) => {
        handleIncoming(event as MessageEvent<string>, type);
      });
    }

    es.onerror = () => {
      if (this.es !== es) return;
      es.close();
      this.es = null;

      if (this.closedByClient || this.turnEnded) {
        return;
      }

      this.attempt += 1;
      if (this.attempt > this.options.maxRetries) {
        this.setState('error');
        this.options.onError?.('SSE 连接中断，重连次数已达上限，请点击重试。');
        return;
      }

      this.setState('reconnecting');
      const delay = Math.min(
        this.options.baseDelayMs * 2 ** (this.attempt - 1),
        this.options.maxDelayMs,
      );
      this.reconnectTimer = setTimeout(() => {
        this.reconnectTimer = null;
        this.openConnection('reconnecting');
      }, delay);
    };
  }
}
