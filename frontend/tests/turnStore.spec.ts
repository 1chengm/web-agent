import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createPinia, setActivePinia } from 'pinia';
import { useAuthStore } from '@/stores/auth';
import { useConversationStore } from '@/stores/conversation';
import { useSiteStore } from '@/stores/site';
import { useTurnStore } from '@/stores/turn';
import { groupBlocksForRender, normalizeMessageBlocks } from '@/utils/blocks';
import { makeTestUser } from './helpers/user';

class StubEventSource {
  static lastUrl = '';
  onopen: ((e: Event) => void) | null = null;
  onmessage: ((e: MessageEvent<string>) => void) | null = null;
  onerror: ((e: Event) => void) | null = null;
  constructor(url: string) {
    StubEventSource.lastUrl = url;
  }
  addEventListener() {}
  close() {}
}

describe('useTurnStore & src/utils/blocks.ts', () => {
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    setActivePinia(createPinia());
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('EventSource', StubEventSource);
    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 7, nickname: 'alice' });
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('submitTurn() transitions SUBMITTING -> RUNNING and preserves 409 conflict error', async () => {
    const turnStore = useTurnStore();
    fetchMock.mockResolvedValueOnce(
      new Response(JSON.stringify({ message: '已有运行中的轮次 (409)' }), {
        status: 409,
        headers: { 'Content-Type': 'application/json' },
      }),
    );

    const failed = await turnStore.submitTurn(12, 'Hello');
    expect(failed).toBe(false);
    expect(turnStore.turnStatus).toBe('ERROR');
    expect(turnStore.errorMessage).toContain('409');

    fetchMock.mockResolvedValueOnce(
      new Response(JSON.stringify({ turnId: 1001 }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    );
    const ok = await turnStore.submitTurn(12, 'Hello again');
    expect(ok).toBe(true);
    expect(turnStore.activeTurnId).toBe(1001);
    expect(turnStore.turnStatus).toBe('RUNNING');
    expect(StubEventSource.lastUrl).toBe('/api/chat/turns/1001/events');
  });

  it('editLastTurn() calls POST /api/chat/turns/edit-last, truncates old last Q&A, appends edited prompt, and starts SSE', async () => {
    const convStore = useConversationStore();
    const turnStore = useTurnStore();
    convStore.activeConversationId = 12;
    convStore.activeConversation = {
      id: 12,
      mode: 'chat',
      parentConversationId: null,
      forkFromMessageId: null,
      title: 'Test',
      sessionId: 'chat-12',
      lastMessageAt: '2026-01-01T00:00:00Z',
      messageCount: 4,
    };
    convStore.messages = [
      {
        id: 10,
        conversationId: 12,
        turnId: 1,
        role: 'user',
        blocks: [{ type: 'text', text: 'First Q' }],
        createdAt: '2026-01-01T00:00:00Z',
      },
      {
        id: 11,
        conversationId: 12,
        turnId: 1,
        role: 'assistant',
        blocks: [{ type: 'text', text: 'First A' }],
        createdAt: '2026-01-01T00:00:00Z',
      },
      {
        id: 12,
        conversationId: 12,
        turnId: 2,
        role: 'user',
        blocks: [{ type: 'text', text: 'Old Second Q' }],
        createdAt: '2026-01-01T00:00:00Z',
      },
      {
        id: 13,
        conversationId: 12,
        turnId: 2,
        role: 'assistant',
        blocks: [{ type: 'text', text: 'Old Second A' }],
        createdAt: '2026-01-01T00:00:00Z',
      },
    ];

    fetchMock.mockResolvedValueOnce(
      new Response(JSON.stringify({ turnId: 2002 }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    );

    const ok = await turnStore.editLastTurn(12, 'Revised Second Q', 12);
    expect(ok).toBe(true);
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/chat/turns/edit-last',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({
          conversationId: 12,
          content: 'Revised Second Q',
          messageId: 12,
          enableThinking: true,
          enableWebSearch: false,
        }),
      }),
    );
    expect(convStore.messages).toHaveLength(3);
    expect(convStore.messages[2].role).toBe('user');
    expect((convStore.messages[2].blocks[0] as { text: string }).text).toBe('Revised Second Q');
    expect(turnStore.activeTurnId).toBe(2002);
    expect(turnStore.turnStatus).toBe('RUNNING');
    expect(StubEventSource.lastUrl).toBe('/api/chat/turns/2002/events');
  });

  it('reconciles deltas, pairs tool_start/tool_result by source, auto-opens WebAppCanvas on ready artifact, and finalizes turn_end', () => {
    const convStore = useConversationStore();
    const turnStore = useTurnStore();
    const siteStore = useSiteStore();

    fetchMock.mockResolvedValue(
      new Response(JSON.stringify({ id: 15, title: 'Cafe', status: 'READY' }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    );

    turnStore.handleFrame({
      id: '1',
      seq: 1,
      type: 'turn_start',
      data: { turnId: 1001, conversationId: 12, mode: 'web_app' },
    });
    turnStore.handleFrame({
      id: '2',
      seq: 2,
      type: 'thinking_delta',
      data: { source: 'main', text: 'Step 1. ' },
    });
    turnStore.handleFrame({
      id: '3',
      seq: 3,
      type: 'thinking_delta',
      data: { source: 'main', text: 'Step 2.' },
    });
    turnStore.handleFrame({
      id: '4',
      seq: 4,
      type: 'status',
      data: { source: 'web-builder', text: '正在启动构建沙箱…' },
    });
    turnStore.handleFrame({
      id: '5',
      seq: 5,
      type: 'tool_start',
      data: { source: 'web-builder', callId: 'c1', name: 'execute', args: { cmd: 'pnpm run build' } },
    });
    turnStore.handleFrame({
      id: '6',
      seq: 6,
      type: 'tool_result',
      data: { source: 'web-builder', callId: 'c1', status: 'success', summary: 'built in 3.8s' },
    });
    turnStore.handleFrame({
      id: '7',
      seq: 7,
      type: 'artifact_update',
      data: {
        artifactId: 42,
        kind: 'web_app',
        status: 'generating',
        title: '咖啡店官网',
      },
    });
    expect(siteStore.isCanvasOpen).toBe(false);

    turnStore.handleFrame({
      id: '8',
      seq: 8,
      type: 'artifact_update',
      data: {
        artifactId: 42,
        kind: 'web_app',
        status: 'ready',
        title: '咖啡店官网',
        version: 3,
        previewUrl: '/sites-preview/7/15/v3/',
        meta: { siteId: 15, canPublish: true },
      },
    });
    expect(siteStore.isCanvasOpen).toBe(true);
    expect(siteStore.activePreviewVersion).toBe(3);
    expect(siteStore.activePreviewUrl).toBe('/sites-preview/7/15/v3/');

    turnStore.handleFrame({
      id: '9',
      seq: 9,
      type: 'text_delta',
      data: { source: 'main', text: '已为您构建完成！' },
    });
    turnStore.handleFrame({
      id: '10',
      seq: 10,
      type: 'usage',
      data: {
        promptTokens: 8123,
        completionTokens: 640,
        elapsedMs: 16420,
        detail: {
          chat: { prompt: 2100, completion: 180 },
          builder: { prompt: 6023, completion: 460 },
        },
      },
    });

    const grouped = groupBlocksForRender(turnStore.streamingBlocks);
    expect(grouped.map((g) => g.kind)).toEqual([
      'thinking',
      'activity_group',
      'artifact',
      'text',
    ]);
    expect(grouped[1].kind === 'activity_group' && grouped[1].source).toBe('web-builder');

    turnStore.handleFrame({
      id: '11',
      seq: 11,
      type: 'turn_end',
      data: { messageId: 88, finishReason: 'stop' },
    });

    expect(turnStore.turnStatus).toBe('DONE');
    expect(turnStore.activeTurnId).toBeNull();
    expect(convStore.messages).toHaveLength(1);
    expect(convStore.messages[0].id).toBe(88);
    expect(convStore.messages[0].usage?.promptTokens).toBe(8123);
  });

  it('stopActiveTurn() calls POST /api/chat/turns/{id}/stop and finalizes partial blocks as interrupted', async () => {
    const convStore = useConversationStore();
    const turnStore = useTurnStore();
    turnStore.activeTurnId = 55;
    turnStore.activeConversationId = 12;
    turnStore.turnStatus = 'RUNNING';
    turnStore.streamingBlocks = [{ type: 'text', source: 'main', text: 'Partial' }];

    fetchMock.mockResolvedValueOnce(
      new Response(JSON.stringify({ turnId: 55, status: 'STOPPED' }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    );

    await turnStore.stopActiveTurn();
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/chat/turns/55/stop',
      expect.objectContaining({ method: 'POST' }),
    );
    expect(turnStore.turnStatus).toBe('STOPPED');
    expect(convStore.messages[0].finishReason).toBe('interrupted');
  });

  it('normalizeMessageBlocks() pairs persisted tool_call and tool_result blocks and resolves artifact siteId', () => {
    const blocks = normalizeMessageBlocks([
      { type: 'tool_call', source: 'web-builder', callId: 'c1', name: 'execute' },
      { type: 'tool_result', source: 'web-builder', callId: 'c1', status: 'success', summary: 'ok' },
      { type: 'artifact', artifactId: 42, kind: 'web_app', version: 2, previewUrl: '/sites-preview/7/15/v2/' },
    ]);

    expect(blocks).toHaveLength(2);
    expect(blocks[0]).toMatchObject({
      type: 'tool_call',
      callId: 'c1',
      status: 'success',
      summary: 'ok',
    });
    expect(blocks[1]).toMatchObject({
      type: 'artifact',
      siteId: 15,
      version: 2,
    });
  });
});
