import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createPinia, setActivePinia } from 'pinia';
import { useAuthStore } from '@/stores/auth';
import { makeTestUser } from './helpers/user';
import { useConversationStore } from '@/stores/conversation';
import { usePptStore } from '@/stores/ppt';
import { useSelectionStore } from '@/stores/selection';
import { useSiteStore } from '@/stores/site';
import { useTurnStore } from '@/stores/turn';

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
    authStore.user = makeTestUser({ id: 7, nickname: 'alice' });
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

  it('forkConversationById() calls /fork, selects forked conversation, and loads full cloned inherited messages', async () => {
    const convStore = useConversationStore();
    const siteStore = useSiteStore();

    convStore.activeConversation = {
      id: 10,
      mode: 'chat',
      parentConversationId: null,
      forkFromMessageId: null,
      title: 'Coffee Brainstorm',
      sessionId: 'chat-10',
      lastMessageAt: '2026-01-01T00:00:00Z',
      messageCount: 2,
    };
    convStore.activeConversationId = 10;
    siteStore.isCanvasOpen = true;

    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.endsWith('/api/chat/conversations/10/fork')) {
        return Promise.resolve(
          jsonRes(200, {
            id: 25,
            parentConversationId: 10,
            forkFromMessageId: 2,
            mode: 'chat',
            title: 'Coffee Brainstorm （分支）',
            sessionId: 'chat-25',
            messageCount: 2,
          }),
        );
      }
      if (url.endsWith('/api/chat/conversations/25')) {
        return Promise.resolve(
          jsonRes(200, {
            conversation: {
              id: 25,
              parentConversationId: 10,
              forkFromMessageId: 2,
              mode: 'chat',
              title: 'Coffee Brainstorm （分支）',
              sessionId: 'chat-25',
              messageCount: 2,
            },
            latestArtifact: null,
            site: null,
          }),
        );
      }
      if (url.includes('/api/chat/conversations/25/messages')) {
        return Promise.resolve(
          jsonRes(200, {
            items: [
              {
                id: 101,
                conversationId: 25,
                turnId: null,
                role: 'user',
                inherited: true,
                blocks: [{ type: 'text', text: 'Let us design a coffee shop site' }],
              },
              {
                id: 102,
                conversationId: 25,
                turnId: null,
                role: 'assistant',
                inherited: true,
                blocks: [{ type: 'text', text: 'Sure, here is a plan.' }],
              },
            ],
            hasMore: false,
          }),
        );
      }
      return Promise.resolve(jsonRes(404, {}));
    });

    const forked = await convStore.forkConversationById(10);
    expect(forked?.id).toBe(25);
    expect(convStore.activeConversationId).toBe(25);
    expect(convStore.activeConversation?.parentConversationId).toBe(10);
    expect(convStore.activeConversation?.forkFromMessageId).toBe(2);
    expect(convStore.messages).toHaveLength(2);
    expect(convStore.messages.every((m) => m.inherited === true)).toBe(true);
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
        forkFromMessageId: null,
        title: 'Active App',
        sessionId: 'chat-10',
        lastMessageAt: '2026-01-01T00:00:00Z',
        messageCount: 1,
      },
      {
        id: 11,
        mode: 'chat',
        parentConversationId: null,
        forkFromMessageId: null,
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

  it('selectConversation() hydrates PptStore for ppt conversations and startNewDraft() resets it', async () => {
    const convStore = useConversationStore();
    const pptStore = usePptStore();

    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.endsWith('/api/chat/conversations/77')) {
        return Promise.resolve(
          jsonRes(200, {
            conversation: { id: 77, mode: 'ppt', title: '年度产品发布 PPT' },
            latestArtifact: null,
            site: null,
          }),
        );
      }
      if (url.includes('/api/chat/conversations/77/messages')) {
        return Promise.resolve(jsonRes(200, { items: [], hasMore: false }));
      }
      if (url.endsWith('/api/ppt/themes')) {
        return Promise.resolve(jsonRes(200, { code: 0, data: [] }));
      }
      if (url.endsWith('/api/ppt/by-conversation/77')) {
        return Promise.resolve(
          jsonRes(200, {
            code: 0,
            data: {
              id: 801,
              conversationId: 77,
              artifactId: 99,
              title: '年度产品发布 PPT',
              themeId: 'editorial',
              status: 'READY',
              stage: 'RENDER',
              revision: 2,
              outline: null,
              slides: [
                {
                  pageIndex: 1,
                  title: '发布亮点',
                  status: 'READY',
                  layoutTree: { type: 'block', blockId: 'b1' },
                  blocks: [{ id: 'b1', type: 'text', text: '欢迎来到年度发布会' }],
                },
              ],
            },
          }),
        );
      }
      return Promise.resolve(jsonRes(404, {}));
    });

    await convStore.selectConversation(77);
    await vi.waitFor(() => {
      expect(pptStore.isCanvasOpen).toBe(true);
      expect(pptStore.deck?.id).toBe(801);
    });

    convStore.startNewDraft('ppt');
    expect(convStore.selectedDraftMode).toBe('ppt');
    expect(pptStore.isCanvasOpen).toBe(false);
    expect(pptStore.deck).toBeNull();

    const selectionStore = useSelectionStore();
    selectionStore.setInspectMode(true);
    selectionStore.addTarget({
      kind: 'ppt_block',
      deckId: 801,
      pageIndex: 1,
      blockId: 'b1',
      blockType: 'text',
      textSnippet: '标题',
    });
    expect(selectionStore.count).toBe(1);

    convStore.startNewDraft('chat');
    expect(selectionStore.count).toBe(0);
    expect(selectionStore.inspectMode).toBe(false);
  });

  it('selectConversation() resumes server-reported activeTurn even when sessionStorage is empty', async () => {
    const convStore = useConversationStore();
    const turnStore = useTurnStore();
    const resumeSpy = vi.spyOn(turnStore, 'resumeTurn').mockImplementation(() => {});
    vi.stubGlobal('EventSource', vi.fn());
    sessionStorage.clear();

    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.endsWith('/api/chat/conversations/88')) {
        return Promise.resolve(
          jsonRes(200, {
            conversation: { id: 88, mode: 'web_app', title: '构建作品集', siteId: 99 },
            latestArtifact: null,
            site: { id: 99, userId: 7, title: '构建作品集', status: 'DRAFT' },
            activeTurn: { turnId: 456, status: 'RUNNING' },
          }),
        );
      }
      if (url.includes('/api/chat/conversations/88/messages')) {
        return Promise.resolve(
          jsonRes(200, {
            items: [
              { id: 301, conversationId: 88, turnId: 456, role: 'user', blocks: [{ type: 'text', text: '做个作品集' }] },
            ],
            hasMore: false,
          }),
        );
      }
      if (url.endsWith('/api/sites/99')) {
        return Promise.resolve(jsonRes(200, { id: 99, userId: 7, title: '构建作品集', status: 'DRAFT' }));
      }
      if (url.endsWith('/api/sites/99/versions')) {
        return Promise.resolve(jsonRes(200, []));
      }
      return Promise.resolve(jsonRes(404, {}));
    });

    await convStore.selectConversation(88);

    expect(resumeSpy).toHaveBeenCalledTimes(1);
    expect(resumeSpy).toHaveBeenCalledWith(456, 88, 0);
  });
});
