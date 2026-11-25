import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { TurnSseClient } from '@/api/sse';
import type { SseConnectionState, SseFrame } from '@/types/sse';

class MockEventSource {
  static instances: MockEventSource[] = [];

  readonly url: string;
  readonly withCredentials: boolean;
  readyState = 0;
  onopen: ((ev: Event) => void) | null = null;
  onmessage: ((ev: MessageEvent<string>) => void) | null = null;
  onerror: ((ev: Event) => void) | null = null;
  closed = false;
  private listeners = new Map<string, Array<(ev: MessageEvent<string>) => void>>();

  constructor(url: string, init?: EventSourceInit) {
    this.url = url;
    this.withCredentials = Boolean(init?.withCredentials);
    MockEventSource.instances.push(this);
  }

  addEventListener(type: string, listener: EventListener): void {
    const arr = this.listeners.get(type) ?? [];
    arr.push(listener as (ev: MessageEvent<string>) => void);
    this.listeners.set(type, arr);
  }

  close(): void {
    this.closed = true;
    this.readyState = 2;
  }

  emitOpen(): void {
    this.readyState = 1;
    this.onopen?.(new Event('open'));
  }

  emitNamed(type: string, data: unknown, lastEventId = ''): void {
    const event = {
      type,
      data: JSON.stringify(data),
      lastEventId,
    } as MessageEvent<string>;
    for (const cb of this.listeners.get(type) ?? []) {
      cb(event);
    }
  }

  emitMessage(data: unknown, lastEventId = ''): void {
    const event = {
      type: 'message',
      data: JSON.stringify(data),
      lastEventId,
    } as MessageEvent<string>;
    this.onmessage?.(event);
  }

  emitError(): void {
    this.onerror?.(new Event('error'));
  }
}

describe('TurnSseClient (src/api/sse.ts)', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    MockEventSource.instances = [];
    vi.stubGlobal('EventSource', MockEventSource);
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it('connects with withCredentials: true and parses all 9 frame types across named & JSON envelope formats', () => {
    const frames: SseFrame[] = [];
    const client = new TurnSseClient({
      onFrame: (f) => frames.push(f),
    });

    client.start(1001);
    expect(MockEventSource.instances).toHaveLength(1);
    const es = MockEventSource.instances[0];
    expect(es.url).toBe('/api/chat/turns/1001/events');
    expect(es.withCredentials).toBe(true);

    es.emitOpen();
    es.emitNamed('turn_start', { turnId: 1001, conversationId: 12, mode: 'web_app' }, '1');
    es.emitMessage({ id: 2, type: 'status', data: { source: 'web-builder', text: '正在启动构建沙箱…' } });
    es.emitNamed('thinking_delta', { source: 'main', text: 'Plan' }, '3');
    es.emitNamed('tool_start', { source: 'web-builder', callId: 'c1', name: 'execute', args: { cmd: 'pnpm build' } }, '4');
    es.emitNamed('tool_result', { source: 'web-builder', callId: 'c1', status: 'success', summary: 'built' }, '5');
    es.emitMessage({ id: 6, type: 'text_delta', data: { source: 'main', text: 'Done!' } });
    es.emitNamed(
      'artifact_update',
      {
        artifactId: 42,
        kind: 'web_app',
        status: 'ready',
        version: 3,
        previewUrl: '/sites-preview/7/15/v3/',
        meta: { siteId: 15, canPublish: true },
      },
      '7',
    );
    es.emitNamed('usage', { promptTokens: 100, completionTokens: 50, elapsedMs: 1200 }, '8');
    es.emitNamed('turn_end', { messageId: 88, finishReason: 'stop' }, '9');

    expect(frames.map((f) => f.type)).toEqual([
      'turn_start',
      'status',
      'thinking_delta',
      'tool_start',
      'tool_result',
      'text_delta',
      'artifact_update',
      'usage',
      'turn_end',
    ]);
    expect(es.closed).toBe(true);
    expect(client.currentState).toBe('closed');
  });

  it('deduplicates frames with seq <= lastSeq and reconnects with ?after=<lastSeq>', () => {
    const frames: SseFrame[] = [];
    const states: SseConnectionState[] = [];
    const client = new TurnSseClient({
      baseDelayMs: 500,
      onFrame: (f) => frames.push(f),
      onStateChange: (s) => states.push(s),
    });

    client.start(50);
    const es1 = MockEventSource.instances[0];
    es1.emitOpen();
    es1.emitNamed('text_delta', { text: 'Hello' }, '10');
    es1.emitNamed('text_delta', { text: 'Duplicate' }, '10');
    es1.emitNamed('text_delta', { text: 'Older' }, '9');
    expect(frames).toHaveLength(1);
    expect(client.currentLastSeq).toBe(10);

    // Transient disconnect
    es1.emitError();
    expect(es1.closed).toBe(true);
    expect(client.currentState).toBe('reconnecting');

    vi.advanceTimersByTime(500);
    expect(MockEventSource.instances).toHaveLength(2);
    const es2 = MockEventSource.instances[1];
    expect(es2.url).toBe('/api/chat/turns/50/events?after=10');

    es2.emitOpen();
    es2.emitNamed('text_delta', { text: 'Duplicate after reconnect' }, '10');
    es2.emitNamed('text_delta', { text: ' World' }, '11');
    expect(frames).toHaveLength(2);
    expect((frames[1].data as { text: string }).text).toBe(' World');
    expect(states).toContain('reconnecting');
  });

  it('transitions to error after exhausting maxRetries and does not reconnect after close()', () => {
    const onError = vi.fn();
    const client = new TurnSseClient({
      maxRetries: 2,
      baseDelayMs: 100,
      onFrame: () => {},
      onError,
    });

    client.start(77);
    MockEventSource.instances[0].emitError();
    vi.advanceTimersByTime(100);
    MockEventSource.instances[1].emitError();
    vi.advanceTimersByTime(200);
    MockEventSource.instances[2].emitError();

    expect(client.currentState).toBe('error');
    expect(onError).toHaveBeenCalledTimes(1);

    // Ensure close() stops any reconnect
    client.start(78);
    const active = MockEventSource.instances[3];
    client.close();
    active.emitError();
    vi.advanceTimersByTime(5000);
    expect(MockEventSource.instances).toHaveLength(4);
  });
});
