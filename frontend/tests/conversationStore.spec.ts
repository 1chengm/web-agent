import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createPinia, setActivePinia } from 'pinia';
import { useAuthStore } from '@/stores/auth';
import { useConversationStore } from '@/stores/conversation';
import { useSiteStore } from '@/stores/site';

function jsonRes(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

describe('useConversationStore & conversation API normalizers', () => {
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    setActivePinia(createPinia());
    vi.stubGlobal('fetch', fetchMock);
    const authStore = useAuthStore();
    authStore.user = { id: 7, username: 'alice' };
    authStore.hydrated = true;
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('loadConversations() normalizes items, records, and raw array shapes', async () => {
    const convStore = useConversationStore();

    fetchMock.mockResolvedValueOnce(
      jsonRes(200, {
        records: [{ id: 1, mode: 'chat', title: 'Chat A' }],
        total: 1,
      }),
    );
    const list1 = await convStore.loadConversations();
    expect(list1).toHaveLength(1);
    expect(list1[0].mode).toBe('chat');

    fetchMock.mockResolvedValueOnce(
      jsonRes(200, [{ id: 2, mode: 'web-app', title: 'App B' }]),
    );
    const list2 = await convStore.loadConversations();
    expect(list2).toHaveLength(1);
    expect(list2[0].mode).toBe('web_app');
  });

  it('selectConversation() sorts descending messages ascending, deduplicates, and hydrates WebAppCanvas via latestArtifact', async () => {
    const convStore = useConversationStore();
    const siteStore = useSiteStore();

    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.endsWith('/api/chat/conversations/12')) {
        return Promise.resolve(
          jsonRes(200, {
            conversation: { id: 12, mode: 'web_app', title: 'Coffee Shop', siteId: 15 },
            latestArtifact: {
              artifactId: 42,
              kind: 'web_app',
              status: 'READY',
              version: 3,
              previewUrl: '/sites-preview/7/15/v3',
              meta: { siteId: 15 },
            },
            site: {
              id: 15,
              userId: 7,
              title: 'Coffee Shop',
              currentVersion: 2,
              previewVersion: 3,
              status: 'READY',
            },
          }),
        );
      }
      if (url.includes('/api/chat/conversations/12/messages')) {
        return Promise.resolve(
          jsonRes(200, {
            items: [
              { id: 20, role: 'assistant', blocks: [{ type: 'text', text: 'Done' }] },
              { id: 10, role: 'user', blocks: [{ type: 'text', text: 'Build coffee site' }] },
              { id: 20, role: 'assistant', blocks: [{ type: 'text', text: 'Done' }] },
            ],
            hasMore: false,
          }),
        );
      }
      if (url.endsWith('/api/sites/15')) {
        return Promise.resolve(
          jsonRes(200, {
            id: 15,
            userId: 7,
            title: 'Coffee Shop',
            currentVersion: 2,
            previewVersion: 3,
            status: 'READY',
          }),
        );
      }
      if (url.endsWith('/api/sites/15/versions')) {
        return Promise.resolve(jsonRes(200, []));
      }
      return Promise.resolve(jsonRes(404, {}));
    });

    await convStore.selectConversation(12);

    expect(convStore.messages.map((m) => m.id)).toEqual([10, 20]);
    expect(siteStore.isCanvasOpen).toBe(true);
    expect(siteStore.activePreviewVersion).toBe(3);
    expect(siteStore.activePreviewUrl).toBe('/sites-preview/7/15/v3/');
  });

  it('ensureConversationForSubmit() creates conversation once in draft mode and reuses it', async () => {
    const convStore = useConversationStore();
    convStore.startNewDraft('web_app');

    fetchMock.mockResolvedValueOnce(
      jsonRes(200, { id: 55, mode: 'web_app', title: 'New App', sessionId: 'chat-55' }),
    );

    const first = await convStore.ensureConversationForSubmit('Build a todo app');
    const second = await convStore.ensureConversationForSubmit('Follow up');

    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(first.id).toBe(55);
    expect(second.id).toBe(55);
    expect(convStore.conversations[0].id).toBe(55);
  });

  it('forkActiveConversation() calls /fork, switches active conversation with seedContext, and resets canvas', async () => {
    const convStore = useConversationStore();
    const siteStore = useSiteStore();

    convStore.activeConversation = {
      id: 10,
      mode: 'chat',
      parentConversationId: null,
      seedContext: null,
      title: 'Coffee Brainstorm',
      sessionId: 'chat-10',
      lastMessageAt: '2026-01-01T00:00:00Z',
      messageCount: 2,
    };
    convStore.activeConversationId = 10;
    convStore.messages = [
      {
        id: 1,
        conversationId: 10,
        turnId: 1,
        role: 'user',
        blocks: [{ type: 'text', text: 'Let us design a coffee shop site' }],
        createdAt: '2026-01-01T00:00:00Z',
      },
    ];
    siteStore.isCanvasOpen = true;

    fetchMock.mockResolvedValueOnce(
      jsonRes(200, {
        id: 25,
        parentConversationId: 10,
        mode: 'web_app',
        seedContext: 'User wants a specialty coffee shop website with menu and booking.',
        title: 'Coffee Brainstorm (应用)',
        sessionId: 'chat-25',
      }),
    );

    const forked = await convStore.forkActiveConversation('web_app');
    expect(forked?.id).toBe(25);
    expect(convStore.activeConversationId).toBe(25);
    expect(convStore.activeConversation?.seedContext).toContain('specialty coffee shop');
    expect(convStore.messages).toEqual([]);
    expect(siteStore.isCanvasOpen).toBe(false);
  });

  it('deleteConversation() calls POST delete API, removes item, resets active draft, and surfaces 409 conflict', async () => {
    const convStore = useConversationStore();
    const siteStore = useSiteStore();
    convStore.conversations = [
      {
        id: 10,
        mode: 'web_app',
        parentConversationId: null,
        seedContext: null,
        title: 'Active App',
        sessionId: 'chat-10',
        lastMessageAt: '2026-01-01T00:00:00Z',
        messageCount: 1,
      },
      {
        id: 11,
        mode: 'chat',
        parentConversationId: null,
        seedContext: null,
        title: 'Other Chat',
        sessionId: 'chat-11',
        lastMessageAt: '2026-01-01T00:00:00Z',
        messageCount: 1,
      },
    ];
    convStore.activeConversationId = 10;
    convStore.activeConversation = convStore.conversations[0];
    siteStore.isCanvasOpen = true;

    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
    const ok = await convStore.deleteConversation(10);

    expect(ok).toBe(true);
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/chat/conversations/10/delete',
      expect.objectContaining({ method: 'POST' }),
    );
    expect(convStore.conversations.map((c) => c.id)).toEqual([11]);
    expect(convStore.activeConversationId).toBeNull();
    expect(convStore.activeConversation).toBeNull();
    expect(siteStore.isCanvasOpen).toBe(false);

    fetchMock.mockResolvedValueOnce(
      jsonRes(409, { message: '当前会话有正在运行的任务，请先停止后再删除' }),
    );
    const conflictOk = await convStore.deleteConversation(11);
    expect(conflictOk).toBe(false);
    expect(convStore.error).toContain('请先停止后再删除');
    expect(convStore.conversations.map((c) => c.id)).toEqual([11]);
  });
});
