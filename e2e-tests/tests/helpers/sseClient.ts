import { env } from './env.ts';

export const STANDARD_SSE_FRAME_TYPES = [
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

export type SseFrameType = (typeof STANDARD_SSE_FRAME_TYPES)[number];

export interface SseFrame {
  seq: number;
  id: string;
  type: SseFrameType | string;
  source?: string;
  data: Record<string, unknown>;
  raw: string;
  receivedAt: number;
}

export interface SseStreamOptions {
  baseUrl?: string;
  turnId: number | string;
  cookieHeader?: string;
  bearerToken?: string;
  lastEventId?: string | number;
  after?: number;
  timeoutMs?: number;
  stopAfterFrames?: number;
  stopOnType?: SseFrameType | string;
  signal?: AbortSignal;
}

export interface SseStreamResult {
  status: number;
  headers: Headers;
  frames: SseFrame[];
  heartbeats: number;
  aborted: boolean;
  error?: unknown;
}

const KNOWN_TYPES = new Set<string>(STANDARD_SSE_FRAME_TYPES);

function normalizeFrame(
  rawId: string,
  rawEvent: string,
  rawData: string,
): SseFrame | null {
  if (!rawData && !rawEvent && !rawId) return null;

  let parsed: Record<string, unknown> = {};
  if (rawData) {
    try {
      const json = JSON.parse(rawData) as unknown;
      if (json && typeof json === 'object' && !Array.isArray(json)) {
        parsed = json as Record<string, unknown>;
      } else {
        parsed = { value: json };
      }
    } catch {
      parsed = { text: rawData };
    }
  }

  let frameType = rawEvent || '';
  let payloadData = parsed;
  let idStr = rawId;
  let envelopeSource: unknown;

  // Support both standard SSE (`event:` + `data:`) and JSON envelope (`{id, type, data}`)
  if (
    (!rawEvent || rawEvent === 'message') &&
    typeof parsed.type === 'string' &&
    parsed.data !== undefined &&
    parsed.data !== null &&
    typeof parsed.data === 'object' &&
    !Array.isArray(parsed.data)
  ) {
    frameType = parsed.type;
    if (!idStr && (typeof parsed.id === 'string' || typeof parsed.id === 'number')) {
      idStr = String(parsed.id);
    }
    if (parsed.source !== undefined) {
      envelopeSource = parsed.source;
    }
    payloadData = parsed.data as Record<string, unknown>;
  }

  if (!frameType) {
    frameType = 'message';
  }

  const numericSeq = Number(idStr);
  const seq = Number.isFinite(numericSeq) && idStr !== '' ? numericSeq : NaN;
  const rawSource = payloadData.source !== undefined ? payloadData.source : envelopeSource;
  const source = typeof rawSource === 'string' ? rawSource : undefined;

  return {
    seq,
    id: idStr,
    type: frameType,
    source,
    data: payloadData,
    raw: rawData,
    receivedAt: Date.now(),
  };
}

export async function streamTurnEvents(
  opts: SseStreamOptions,
): Promise<SseStreamResult> {
  const base = (opts.baseUrl ?? env.baseUrl).replace(/\/+$/, '');
  const qs = opts.after !== undefined ? `?after=${encodeURIComponent(String(opts.after))}` : '';
  const url = `${base}/api/chat/turns/${opts.turnId}/events${qs}`;

  const headers = new Headers({
    Accept: 'text/event-stream',
  });
  if (opts.cookieHeader) {
    headers.set('Cookie', opts.cookieHeader);
  }
  if (opts.bearerToken) {
    headers.set('Authorization', `Bearer ${opts.bearerToken}`);
  }
  if (opts.lastEventId !== undefined) {
    headers.set('Last-Event-ID', String(opts.lastEventId));
  }

  const internalAbort = new AbortController();
  const timeoutMs = opts.timeoutMs ?? env.buildTimeoutMs;
  const timer = setTimeout(() => internalAbort.abort(new Error(`SSE timeout after ${timeoutMs}ms`)), timeoutMs);

  const onExternalAbort = (): void => {
    internalAbort.abort(opts.signal?.reason ?? new Error('External abort'));
  };
  if (opts.signal) {
    if (opts.signal.aborted) {
      clearTimeout(timer);
      return {
        status: 0,
        headers: new Headers(),
        frames: [],
        heartbeats: 0,
        aborted: true,
      };
    }
    opts.signal.addEventListener('abort', onExternalAbort, { once: true });
  }

  const frames: SseFrame[] = [];
  let heartbeats = 0;
  let aborted = false;
  let status = 0;
  let responseHeaders = new Headers();

  try {
    const res = await fetch(url, {
      method: 'GET',
      headers,
      redirect: 'manual',
      signal: internalAbort.signal,
    });
    status = res.status;
    responseHeaders = res.headers;

    if (!res.ok || !res.body) {
      await res.text().catch(() => '');
      return { status, headers: responseHeaders, frames, heartbeats, aborted: false };
    }

    const reader = res.body.getReader();
    const decoder = new TextDecoder('utf-8');
    let buffer = '';
    let curId = '';
    let curEvent = '';
    let curDataLines: string[] = [];

    const flushEvent = (): boolean => {
      if (!curId && !curEvent && curDataLines.length === 0) return false;
      const frame = normalizeFrame(curId, curEvent, curDataLines.join('\n'));
      curId = '';
      curEvent = '';
      curDataLines = [];
      if (!frame) return false;
      frames.push(frame);

      if (
        (opts.stopAfterFrames !== undefined && frames.length >= opts.stopAfterFrames) ||
        (opts.stopOnType !== undefined && frame.type === opts.stopOnType)
      ) {
        aborted = true;
        internalAbort.abort(new Error('Intentional test stop'));
        return true;
      }
      return false;
    };

    while (true) {
      const { value, done } = await reader.read();
      if (done) {
        buffer += decoder.decode();
        break;
      }
      buffer += decoder.decode(value, { stream: true });

      let nlIndex = buffer.indexOf('\n');
      while (nlIndex !== -1) {
        const rawLine = buffer.slice(0, nlIndex);
        buffer = buffer.slice(nlIndex + 1);
        const line = rawLine.endsWith('\r') ? rawLine.slice(0, -1) : rawLine;

        if (line === '') {
          if (flushEvent()) {
            await reader.cancel().catch(() => undefined);
            return { status, headers: responseHeaders, frames, heartbeats, aborted };
          }
        } else if (line.startsWith(':')) {
          heartbeats += 1;
        } else {
          const colonIdx = line.indexOf(':');
          const field = colonIdx >= 0 ? line.slice(0, colonIdx) : line;
          let fieldVal = colonIdx >= 0 ? line.slice(colonIdx + 1) : '';
          if (fieldVal.startsWith(' ')) fieldVal = fieldVal.slice(1);

          if (field === 'id') {
            curId = fieldVal;
          } else if (field === 'event') {
            curEvent = fieldVal;
          } else if (field === 'data') {
            curDataLines.push(fieldVal);
          }
        }

        nlIndex = buffer.indexOf('\n');
      }
    }

    // Flush trailing buffered line/event at EOF
    if (buffer.trim().length > 0) {
      const line = buffer.endsWith('\r') ? buffer.slice(0, -1) : buffer;
      if (line.startsWith(':')) {
        heartbeats += 1;
      } else {
        const colonIdx = line.indexOf(':');
        const field = colonIdx >= 0 ? line.slice(0, colonIdx) : line;
        let fieldVal = colonIdx >= 0 ? line.slice(colonIdx + 1) : '';
        if (fieldVal.startsWith(' ')) fieldVal = fieldVal.slice(1);
        if (field === 'id') curId = fieldVal;
        else if (field === 'event') curEvent = fieldVal;
        else if (field === 'data') curDataLines.push(fieldVal);
      }
    }
    flushEvent();

    return { status, headers: responseHeaders, frames, heartbeats, aborted };
  } catch (err: unknown) {
    if (internalAbort.signal.aborted && aborted) {
      return { status, headers: responseHeaders, frames, heartbeats, aborted: true };
    }
    if (opts.signal?.aborted) {
      return { status, headers: responseHeaders, frames, heartbeats, aborted: true };
    }
    return {
      status,
      headers: responseHeaders,
      frames,
      heartbeats,
      aborted: internalAbort.signal.aborted,
      error: err,
    };
  } finally {
    clearTimeout(timer);
    if (opts.signal) {
      opts.signal.removeEventListener('abort', onExternalAbort);
    }
  }
}

export function assertMonotonicSeqs(
  frames: SseFrame[],
  minExclusiveSeq = 0,
): void {
  let prev = minExclusiveSeq;
  for (const f of frames) {
    if (!Number.isInteger(f.seq)) {
      throw new Error(`SSE frame ${f.type} missing integer id/seq: got "${f.id}"`);
    }
    if (f.seq <= prev) {
      throw new Error(
        `SSE sequence not strictly monotonic: frame ${f.type} has seq=${f.seq}, expected > ${prev}`,
      );
    }
    prev = f.seq;
  }
}

export function assertValidSseContract(
  frames: SseFrame[],
  expectedMode?: 'chat' | 'web_app',
): void {
  if (frames.length < 2) {
    throw new Error(`Expected >= 2 SSE frames, got ${frames.length}`);
  }
  assertMonotonicSeqs(frames, 0);

  for (const f of frames) {
    if (!KNOWN_TYPES.has(f.type)) {
      throw new Error(`Unexpected SSE frame type "${f.type}" (raw=${f.raw})`);
    }
  }

  const first = frames[0];
  if (first.type !== 'turn_start') {
    throw new Error(`First SSE frame must be turn_start, got ${first.type}`);
  }
  if (typeof first.data.turnId !== 'number') {
    throw new Error(`turn_start missing numeric turnId: ${JSON.stringify(first.data)}`);
  }
  if (typeof first.data.conversationId !== 'number') {
    throw new Error(`turn_start missing numeric conversationId: ${JSON.stringify(first.data)}`);
  }
  if (expectedMode && first.data.mode !== expectedMode) {
    throw new Error(`turn_start expected mode=${expectedMode}, got ${String(first.data.mode)}`);
  }

  const last = frames[frames.length - 1];
  if (last.type !== 'turn_end') {
    throw new Error(`Last SSE frame must be turn_end, got ${last.type}`);
  }
  if (typeof last.data.finishReason !== 'string') {
    throw new Error(`turn_end missing finishReason: ${JSON.stringify(last.data)}`);
  }

  for (const f of frames) {
    if (
      f.type === 'status' ||
      f.type === 'thinking_delta' ||
      f.type === 'tool_start' ||
      f.type === 'tool_result' ||
      f.type === 'text_delta'
    ) {
      if (
        f.data.source !== undefined &&
        (typeof f.data.source !== 'string' || f.data.source.length === 0)
      ) {
        throw new Error(`Invalid data.source on ${f.type}: ${JSON.stringify(f.data.source)}`);
      }
      if (typeof f.source !== 'string' || f.source.length === 0) {
        throw new Error(`Missing or invalid source on ${f.type}: ${String(f.source)}`);
      }
    }
    if (f.type === 'artifact_update') {
      if (typeof f.data.status !== 'string' || typeof f.data.kind !== 'string') {
        throw new Error(`Invalid artifact_update payload: ${JSON.stringify(f.data)}`);
      }
    }
    if (f.type === 'usage') {
      if (typeof f.data.promptTokens !== 'number' || typeof f.data.completionTokens !== 'number') {
        throw new Error(`Invalid usage payload: ${JSON.stringify(f.data)}`);
      }
    }
  }
}

export function collectText(frames: SseFrame[]): string {
  return frames
    .filter((f) => f.type === 'text_delta')
    .map((f) => (typeof f.data.text === 'string' ? f.data.text : ''))
    .join('');
}

export function collectThinking(frames: SseFrame[]): string {
  return frames
    .filter((f) => f.type === 'thinking_delta')
    .map((f) => (typeof f.data.text === 'string' ? f.data.text : ''))
    .join('');
}

export function findArtifactUpdates(
  frames: SseFrame[],
  status?: 'generating' | 'ready' | 'failed',
): SseFrame[] {
  return frames.filter((f) => {
    if (f.type !== 'artifact_update') return false;
    if (!status) return true;
    return String(f.data.status).toLowerCase() === status;
  });
}
