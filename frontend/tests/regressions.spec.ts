import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import { createMemoryHistory } from 'vue-router';
import { ApiError, apiRequest, resetApiClientHooks } from '@/api/client';
import { parseSseEvent } from '@/api/sse';
import ChatStream from '@/components/ChatStream.vue';
import CodeViewer from '@/components/CodeViewer.vue';
import Composer from '@/components/Composer.vue';
import VersionCard from '@/components/VersionCard.vue';
import WebAppCanvas from '@/components/WebAppCanvas.vue';
import { createAppRouter } from '@/router';
import { resetAuthHydrationCache, useAuthStore } from '@/stores/auth';
import { useConversationStore } from '@/stores/conversation';
import { useSiteStore } from '@/stores/site';
import { useTurnStore } from '@/stores/turn';
import { normalizeMessageBlocks } from '@/utils/blocks';
import { normalizeFileTree } from '@/utils/fileTree';
import LoginView from '@/views/LoginView.vue';
import RegisterView from '@/views/RegisterView.vue';
import WorkspaceView from '@/views/WorkspaceView.vue';
import { makeTestUser } from './helpers/user';

function jsonRes(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function deferred<T>() {
  let resolve!: (val: T) => void;
  let reject!: (err: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

class MockEventSource {
  static instances: MockEventSource[] = [];
  readonly url: string;
  onopen: ((ev: Event) => void) | null = null;
  onmessage: ((ev: MessageEvent<string>) => void) | null = null;
  onerror: ((ev: Event) => void) | null = null;
  closed = false;

  constructor(url: string) {
    this.url = url;
    MockEventSource.instances.push(this);
  }
  addEventListener() {}
  close() {
    this.closed = true;
  }
  emitError() {
    this.onerror?.(new Event('error'));
  }
}

describe('Iteration 1 Challenger & Reviewer Regression Suite', () => {
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    setActivePinia(createPinia());
    resetAuthHydrationCache();
    resetApiClientHooks();
    MockEventSource.instances = [];
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    resetAuthHydrationCache();
    resetApiClientHooks();
  });

  it('[C1-1] LoginView safeRedirect rejects backslash, control characters, and traversal open-redirects', async () => {
    const vectors = ['/\\evil.com', '/c/12\n', '/..//evil.com', '//evil.com', 'https://evil.com'];

    for (const vector of vectors) {
      setActivePinia(createPinia());
      const authStore = useAuthStore();
      authStore.hydrated = true;
      vi.spyOn(authStore, 'login').mockResolvedValue(makeTestUser({ id: 7, nickname: 'alice' }));

      const router = createAppRouter(createMemoryHistory());
      await router.push({ path: '/login', query: { redirect: vector } });
      await router.isReady();
      const replaceSpy = vi.spyOn(router, 'replace');

      const wrapper = mount(LoginView, { global: { plugins: [router] } });
      await wrapper.find('#login-account').setValue('alice@example.com');
      await wrapper.find('#login-password').setValue('secret123');
      await wrapper.find('form').trigger('submit');
      await flushPromises();

      expect(replaceSpy).toHaveBeenCalledWith('/');
      wrapper.unmount();
    }

    // Valid internal path still succeeds
    setActivePinia(createPinia());
    const authStore = useAuthStore();
    authStore.hydrated = true;
    vi.spyOn(authStore, 'login').mockResolvedValue(makeTestUser({ id: 7, nickname: 'alice' }));

    const router = createAppRouter(createMemoryHistory());
    await router.push({ path: '/login', query: { redirect: '/c/42?tab=preview' } });
    await router.isReady();
    const replaceSpy = vi.spyOn(router, 'replace');

    const wrapper = mount(LoginView, { global: { plugins: [router] } });
    await wrapper.find('#login-account').setValue('alice@example.com');
    await wrapper.find('#login-password').setValue('secret123');
    await wrapper.find('form').trigger('submit');
    await flushPromises();

    expect(replaceSpy).toHaveBeenCalledWith('/c/42?tab=preview');
    wrapper.unmount();
  });

  it('[C1-2] Composer prevents double-submit race from / draft while createConversation is in flight', async () => {
    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 7, nickname: 'alice' });
    authStore.hydrated = true;

    const convDeferred = deferred<Response>();
    let createCalls = 0;
    let turnCalls = 0;
    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.endsWith('/api/chat/conversations')) {
        createCalls += 1;
        return convDeferred.promise;
      }
      if (url.endsWith('/api/chat/turns')) {
        turnCalls += 1;
        return Promise.resolve(jsonRes(200, { turnId: 501 }));
      }
      return Promise.resolve(jsonRes(200, {}));
    });
    vi.stubGlobal('EventSource', MockEventSource);

    const router = createAppRouter(createMemoryHistory());
    await router.push('/');
    await router.isReady();

    const wrapper = mount(Composer, { global: { plugins: [router] } });
    const textarea = wrapper.find('[data-testid="composer-input"]');
    await textarea.setValue('Build a weather dashboard');

    await textarea.trigger('keydown', { key: 'Enter' });
    await wrapper.find('[data-testid="composer-send-btn"]').trigger('click');
    await textarea.trigger('keydown', { key: 'Enter' });

    expect(createCalls).toBe(1);
    expect(
      (wrapper.find('[data-testid="composer-send-btn"]').element as HTMLButtonElement).disabled,
    ).toBe(true);

    convDeferred.resolve(
      jsonRes(200, { id: 88, mode: 'chat', title: 'Weather', sessionId: 'chat-88' }),
    );
    await flushPromises();

    expect(createCalls).toBe(1);
    expect(turnCalls).toBe(1);
    wrapper.unmount();
  });

  it('[C1-3] apiRequest rejects Result<T> failure envelopes even when data field is omitted', async () => {
    fetchMock.mockResolvedValueOnce(jsonRes(200, { code: 500, message: 'err' }));
    await expect(apiRequest('/api/test')).rejects.toSatisfy(
      (err: unknown) =>
        err instanceof ApiError && err.message === 'err' && err.code === 500,
    );

    fetchMock.mockResolvedValueOnce(jsonRes(200, { code: 4001, msg: 'bad msg' }));
    await expect(apiRequest('/api/test')).rejects.toSatisfy(
      (err: unknown) =>
        err instanceof ApiError && err.message === 'bad msg' && err.code === 4001,
    );

    fetchMock.mockResolvedValueOnce(jsonRes(200, { success: false, message: 'denied' }));
    await expect(apiRequest('/api/test')).rejects.toSatisfy(
      (err: unknown) => err instanceof ApiError && err.message === 'denied',
    );
  });

  it('[C1-4] authStore.hydrateSession() does not overwrite fresh login/register or cleared session', async () => {
    const authStore = useAuthStore();
    const meDeferred = deferred<Response>();

    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.endsWith('/api/users/profile')) return meDeferred.promise;
      if (url.endsWith('/api/users/login')) {
        return Promise.resolve(
          jsonRes(200, { token: 'fresh-jwt', user: { id: 99, nickname: 'freshUser', email: 'fresh@example.com' } }),
        );
      }
      return Promise.resolve(jsonRes(200, {}));
    });

    const hydrationPromise = authStore.hydrateSession();
    await authStore.login({ account: 'fresh@example.com', password: 'secret' });

    // Stale 401 from /api/users/profile resolves AFTER login succeeded
    meDeferred.resolve(jsonRes(401, { message: 'Unauthorized' }));
    await hydrationPromise;

    expect(authStore.user).toMatchObject({ id: 99, nickname: 'freshUser' });
    expect(authStore.token).toBe('fresh-jwt');
    expect(authStore.isAuthenticated).toBe(true);

    // Also test stale 200 resolving AFTER clearSession()
    resetAuthHydrationCache();
    const meDeferred2 = deferred<Response>();
    fetchMock.mockImplementationOnce(() => meDeferred2.promise);
    const hydrationPromise2 = authStore.hydrateSession(true);
    authStore.clearSession();
    meDeferred2.resolve(jsonRes(200, { id: 1, nickname: 'staleUser', email: 'stale@example.com' }));
    await hydrationPromise2;

    expect(authStore.user).toBeNull();
    expect(authStore.token).toBeNull();
  });

  it('[C1-5] conversationStore.loadOlderMessages() uses smallest positive ID for beforeId and keeps negative optimistic IDs trailing', async () => {
    const convStore = useConversationStore();
    convStore.activeConversationId = 10;
    convStore.activeConversation = {
      id: 10,
      mode: 'chat',
      parentConversationId: null,
      forkFromMessageId: null,
      title: 'Chat',
      sessionId: 'chat-10',
      lastMessageAt: '',
      messageCount: 3,
    };
    convStore.hasMoreMessages = true;
    convStore.messages = [
      {
        id: 100,
        conversationId: 10,
        turnId: 1,
        role: 'user',
        blocks: [{ type: 'text', text: 'msg 100' }],
        createdAt: '',
      },
      {
        id: 101,
        conversationId: 10,
        turnId: 1,
        role: 'assistant',
        blocks: [{ type: 'text', text: 'msg 101' }],
        createdAt: '',
      },
      {
        id: -Date.now(),
        conversationId: 10,
        turnId: 2,
        role: 'user',
        blocks: [{ type: 'text', text: 'latest optimistic msg' }],
        createdAt: '',
      },
    ];

    fetchMock.mockResolvedValueOnce(
      jsonRes(200, {
        items: [
          { id: 99, role: 'assistant', blocks: [{ type: 'text', text: 'msg 99' }] },
          { id: 98, role: 'user', blocks: [{ type: 'text', text: 'msg 98' }] },
        ],
        hasMore: false,
      }),
    );

    await convStore.loadOlderMessages();

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/chat/conversations/10/messages?beforeId=100&limit=50',
      expect.any(Object),
    );
    expect(convStore.messages.map((m) => m.blocks[0])).toMatchObject([
      { text: 'msg 98' },
      { text: 'msg 99' },
      { text: 'msg 100' },
      { text: 'msg 101' },
      { text: 'latest optimistic msg' },
    ]);
  });

  it('[C1-6] conversationStore.selectConversation() clears stale data on switch/error and guards loadingDetail race', async () => {
    const convStore = useConversationStore();
    const siteStore = useSiteStore();

    // Seed previous conversation 10
    convStore.activeConversationId = 10;
    convStore.activeConversation = {
      id: 10,
      mode: 'web_app',
      parentConversationId: null,
      forkFromMessageId: null,
      title: 'Conv 10',
      sessionId: 'chat-10',
      lastMessageAt: '',
      messageCount: 1,
    };
    convStore.messages = [
      {
        id: 1,
        conversationId: 10,
        turnId: 1,
        role: 'user',
        blocks: [{ type: 'text', text: 'old msg' }],
        createdAt: '',
      },
    ];
    siteStore.isCanvasOpen = true;
    siteStore.site = {
      id: 15,
      title: 'Old Site',
      currentVersion: null,
      previewVersion: 1,
      status: 'READY',
    };

    // Switch to failing conv 20
    fetchMock.mockResolvedValueOnce(jsonRes(500, { message: 'Load failed' }));
    fetchMock.mockResolvedValueOnce(jsonRes(500, { message: 'Load failed' }));
    await convStore.selectConversation(20);

    expect(convStore.activeConversation).toBeNull();
    expect(convStore.messages).toEqual([]);
    expect(siteStore.isCanvasOpen).toBe(false);
    expect(siteStore.site).toBeNull();
    expect(convStore.error).toBe('Load failed');

    // Slow conv 30 vs slower conv 40 race on loadingDetail
    const d30 = deferred<void>();
    const d40 = deferred<void>();
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/30')) {
        await d30.promise;
        return jsonRes(500, { message: 'stale 30 error' });
      }
      if (url.includes('/40/messages')) {
        await d40.promise;
        return jsonRes(200, { items: [], hasMore: false });
      }
      if (url.includes('/40')) {
        await d40.promise;
        return jsonRes(200, {
          conversation: { id: 40, mode: 'chat', title: 'Conv 40' },
          latestArtifact: null,
          site: null,
        });
      }
      return jsonRes(200, {});
    });

    const p30 = convStore.selectConversation(30);
    const p40 = convStore.selectConversation(40);
    expect(convStore.loadingDetail).toBe(true);

    d30.resolve();
    await p30;

    // Conv 30 settling must NOT clear loadingDetail or set error while conv 40 is still loading
    expect(convStore.loadingDetail).toBe(true);
    expect(convStore.error).toBeNull();
    expect(convStore.activeConversationId).toBe(40);

    d40.resolve();
    await p40;
    expect(convStore.loadingDetail).toBe(false);
    expect(convStore.activeConversation?.id).toBe(40);
  });

  it('[C1-7] WorkspaceView hides removed composer fork button and hides edit-last-user-msg-btn while turnStore.isRunning is true', async () => {
    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 7, nickname: 'alice' });
    authStore.hydrated = true;

    const convStore = useConversationStore();
    vi.spyOn(convStore, 'loadConversations').mockResolvedValue([]);
    convStore.activeConversationId = 10;
    convStore.activeConversation = {
      id: 10,
      mode: 'chat',
      parentConversationId: null,
      forkFromMessageId: null,
      title: 'Chat',
      sessionId: 'chat-10',
      lastMessageAt: '',
      messageCount: 1,
    };
    convStore.messages = [
      {
        id: 1,
        conversationId: 10,
        turnId: 1,
        role: 'user',
        blocks: [{ type: 'text', text: 'hello' }],
        createdAt: '',
      },
    ];

    const turnStore = useTurnStore();
    turnStore.turnStatus = 'RUNNING';

    const router = createAppRouter(createMemoryHistory());
    await router.push('/c/10');
    await router.isReady();

    const wrapper = mount(WorkspaceView, { global: { plugins: [router] } });
    expect(wrapper.find('[data-testid="header-fork-btn"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="fork-to-webapp-btn"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="edit-last-user-msg-btn"]').exists()).toBe(false);

    turnStore.turnStatus = 'DONE';
    await wrapper.vm.$nextTick();
    expect(wrapper.find('[data-testid="edit-last-user-msg-btn"]').exists()).toBe(true);
    wrapper.unmount();
  });

  it('[C2-1] useSiteStore.refreshSiteAndVersions() ignores stale responses after resetCanvas / conversation switch', async () => {
    const siteStore = useSiteStore();
    const site15Deferred = deferred<Response>();
    const versions15Deferred = deferred<Response>();

    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url === '/api/sites/15') return site15Deferred.promise;
      if (url === '/api/sites/15/versions') return versions15Deferred.promise;
      return Promise.resolve(jsonRes(200, {}));
    });

    siteStore.hydrateFromConversation(
      {
        id: 1,
        mode: 'web_app',
        parentConversationId: null,
        forkFromMessageId: null,
        title: 'App 1',
        sessionId: 's1',
        siteId: 15,
        lastMessageAt: '',
        messageCount: 1,
      },
      {
        artifactId: 1,
        kind: 'web_app',
        status: 'READY',
        version: 1,
        previewUrl: '/sites-preview/7/15/v1/',
      },
      null,
      7,
    );

    // Switch to chat conversation -> resets canvas
    siteStore.resetCanvas();
    expect(siteStore.site).toBeNull();

    // Now stale site 15 requests resolve
    site15Deferred.resolve(
      jsonRes(200, { id: 15, userId: 7, title: 'Leaked', status: 'READY' }),
    );
    versions15Deferred.resolve(
      jsonRes(200, [{ version: 1, status: 'PREVIEW', createdAt: '' }]),
    );
    await flushPromises();

    expect(siteStore.site).toBeNull();
    expect(siteStore.versions).toEqual([]);
    expect(siteStore.isCanvasOpen).toBe(false);
  });

  it('[C2-2] useSiteStore.selectFile() and loadFileTree() do not allow late rejections to clobber active file/version', async () => {
    const siteStore = useSiteStore();
    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Site 15',
      currentVersion: 1,
      previewVersion: 2,
      status: 'READY',
    };
    siteStore.activePreviewVersion = 2;
    siteStore.fileTreeByVersion = {
      '15:v2': [
        { name: 'App.vue', path: 'src/App.vue', type: 'file' },
        { name: 'package.json', path: 'package.json', type: 'file' },
      ],
    };
    siteStore.fileContentCache = {
      '15:v2:package.json': '{"name":"ok"}',
    };

    const slowAppDeferred = deferred<Response>();
    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.includes('src%2FApp.vue')) return slowAppDeferred.promise;
      if (url.includes('/files?version=3')) return slowAppDeferred.promise;
      return Promise.resolve(jsonRes(404, {}));
    });

    const wrapper = mount(CodeViewer);
    const pendingApp = siteStore.selectFile('src/App.vue');
    // User switches to cached package.json while src/App.vue is still loading
    await siteStore.selectFile('package.json');
    await wrapper.vm.$nextTick();
    expect(wrapper.find('[data-testid="code-content"]').text()).toBe('{"name":"ok"}');

    // Late rejection for src/App.vue
    slowAppDeferred.reject(new Error('Network timeout'));
    await pendingApp;
    await wrapper.vm.$nextTick();

    expect(siteStore.fileContentError).toBeNull();
    expect(siteStore.loadingFileContent).toBe(false);
    expect(wrapper.find('[data-testid="code-content"]').text()).toBe('{"name":"ok"}');

    // Also test loadFileTree version race
    const v3Deferred = deferred<Response>();
    fetchMock.mockImplementationOnce(() => v3Deferred.promise);
    siteStore.activePreviewVersion = 3;
    const pendingTree = siteStore.loadFileTree(15, 3);
    // Switch back to v2 (cached)
    siteStore.activePreviewVersion = 2;
    await siteStore.loadFileTree(15, 2);

    v3Deferred.reject(new Error('v3 failed'));
    await pendingTree;
    expect(siteStore.filesError).toBeNull();
    expect(siteStore.loadingFiles).toBe(false);
    wrapper.unmount();
  });

  it('[C2-3] useTurnStore.stopActiveTurn() cancels pending SSE backoff timer before POST /stop resolves', async () => {
    vi.useFakeTimers();
    vi.stubGlobal('EventSource', MockEventSource);

    const stopDeferred = deferred<Response>();
    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.endsWith('/api/chat/turns')) {
        return Promise.resolve(jsonRes(200, { turnId: 888 }));
      }
      if (url.endsWith('/api/chat/turns/888/stop')) {
        return stopDeferred.promise;
      }
      return Promise.resolve(jsonRes(200, {}));
    });

    const turnStore = useTurnStore();
    await turnStore.submitTurn(12, 'Build app');
    expect(MockEventSource.instances).toHaveLength(1);

    // Drop connection -> enters reconnecting with 1000ms timer
    MockEventSource.instances[0].emitError();
    expect(turnStore.connectionState).toBe('reconnecting');

    const stopPromise = turnStore.stopActiveTurn();
    // Advance past 1000ms reconnect delay while POST /stop is still pending
    vi.advanceTimersByTime(1500);
    expect(MockEventSource.instances).toHaveLength(1);

    stopDeferred.resolve(jsonRes(200, { turnId: 888, status: 'STOPPED' }));
    await stopPromise;
    expect(turnStore.turnStatus).toBe('STOPPED');
  });

  it('[C2-4] normalizeFileTree() nests flat file DTOs that include a name field', () => {
    const tree = normalizeFileTree({
      files: [
        { name: 'App.vue', path: 'src/components/App.vue', type: 'file', size: 120 },
        { name: 'main.ts', path: 'src/main.ts', type: 'file', size: 80 },
      ],
    });

    expect(tree).toHaveLength(1);
    expect(tree[0]).toMatchObject({ name: 'src', path: 'src', type: 'directory' });
    expect(tree[0].children?.[0]).toMatchObject({
      name: 'components',
      path: 'src/components',
      type: 'directory',
    });
    expect(tree[0].children?.[0].children?.[0]).toMatchObject({
      name: 'App.vue',
      path: 'src/components/App.vue',
      type: 'file',
      size: 120,
    });
    expect(tree[0].children?.[1]).toMatchObject({
      name: 'main.ts',
      path: 'src/main.ts',
      type: 'file',
      size: 80,
    });
  });

  it('[C2-5] normalizeMessageBlocks() pairs callId-less tool_result with matching running source', () => {
    const blocks = normalizeMessageBlocks([
      { type: 'tool_call', source: 'main', callId: 'm1', name: 'search', status: 'running' },
      { type: 'tool_call', source: 'web-builder', callId: 'b1', name: 'build', status: 'success' },
      { type: 'tool_result', source: 'main', status: 'error', summary: 'main failed' },
    ]);

    expect(blocks).toHaveLength(2);
    expect(blocks[0]).toMatchObject({
      callId: 'm1',
      source: 'main',
      status: 'error',
      summary: 'main failed',
    });
    expect(blocks[1]).toMatchObject({
      callId: 'b1',
      source: 'web-builder',
      status: 'success',
    });
  });

  it('[C2-6] parseSseEvent() preserves sibling fields on named events whose payload contains type & data', () => {
    const frame = parseSseEvent(
      'tool_result',
      JSON.stringify({
        source: 'web-builder',
        callId: 'c1',
        status: 'success',
        type: 'custom_tool',
        data: { nested: 123 },
      }),
      '5',
    );

    expect(frame).not.toBeNull();
    expect(frame?.type).toBe('tool_result');
    expect(frame?.seq).toBe(5);
    expect(frame?.data).toEqual({
      source: 'web-builder',
      callId: 'c1',
      status: 'success',
      type: 'custom_tool',
      data: { nested: 123 },
    });
  });

  it('[R1-1] LoginView and RegisterView clear stale authStore.error on mount', async () => {
    const authStore = useAuthStore();
    authStore.hydrated = true;

    authStore.error = '用户名已存在';
    const loginRouter = createAppRouter(createMemoryHistory());
    const loginWrapper = mount(LoginView, { global: { plugins: [loginRouter] } });
    await loginWrapper.vm.$nextTick();
    expect(authStore.error).toBeNull();
    expect(loginWrapper.find('[role="alert"]').exists()).toBe(false);
    loginWrapper.unmount();

    authStore.error = '用户名或密码错误';
    const regRouter = createAppRouter(createMemoryHistory());
    const regWrapper = mount(RegisterView, { global: { plugins: [regRouter] } });
    await regWrapper.vm.$nextTick();
    expect(authStore.error).toBeNull();
    expect(regWrapper.find('[role="alert"]').exists()).toBe(false);
    regWrapper.unmount();
  });

  it('[R2-3] VersionCard disables card and ignores clicks when status is failed even with version set', async () => {
    const wrapper = mount(VersionCard, {
      props: {
        block: {
          type: 'artifact',
          artifactId: 99,
          kind: 'web_app',
          status: 'failed',
          title: 'Failed Build',
          version: 4,
          meta: { error: 'Vite build error' },
        },
      },
    });

    const btn = wrapper.find('[data-testid="version-card-v4"]');
    expect((btn.element as HTMLButtonElement).disabled).toBe(true);
    await btn.trigger('click');
    expect(wrapper.emitted('preview')).toBeUndefined();
    wrapper.unmount();
  });

  it('[R2-4] WebAppCanvas closes rollbackMenuOpen on Escape and outside click and cleans up listeners on unmount', async () => {
    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 7, nickname: 'alice' });

    const siteStore = useSiteStore();
    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Coffee',
      currentVersion: 1,
      previewVersion: 2,
      status: 'READY',
    };
    siteStore.versions = [
      { version: 2, status: 'PREVIEW', createdAt: '' },
      { version: 1, status: 'ACTIVE', createdAt: '' },
    ];
    siteStore.activePreviewVersion = 2;
    siteStore.isCanvasOpen = true;

    const removeSpy = vi.spyOn(document, 'removeEventListener');
    const wrapper = mount(WebAppCanvas, { attachTo: document.body });

    await wrapper.find('[data-testid="rollback-trigger"]').trigger('click');
    expect(wrapper.find('[data-testid="rollback-menu"]').exists()).toBe(true);

    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
    await wrapper.vm.$nextTick();
    expect(wrapper.find('[data-testid="rollback-menu"]').exists()).toBe(false);

    await wrapper.find('[data-testid="rollback-trigger"]').trigger('click');
    expect(wrapper.find('[data-testid="rollback-menu"]').exists()).toBe(true);

    document.body.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    await wrapper.vm.$nextTick();
    expect(wrapper.find('[data-testid="rollback-menu"]').exists()).toBe(false);

    wrapper.unmount();
    expect(removeSpy).toHaveBeenCalledWith('click', expect.any(Function));
    expect(removeSpy).toHaveBeenCalledWith('keydown', expect.any(Function));
  });
});

describe('Iteration 2 Challenger & Reviewer Remediation Regression Suite', () => {
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    setActivePinia(createPinia());
    resetAuthHydrationCache();
    resetApiClientHooks();
    MockEventSource.instances = [];
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    resetAuthHydrationCache();
    resetApiClientHooks();
  });

  it('[DEEP-2] publishVersion() ignores stale resolution after resetCanvas()', async () => {
    const siteStore = useSiteStore();
    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Site 15',
      currentVersion: 1,
      previewVersion: 2,
      status: 'READY',
    };
    siteStore.activePreviewVersion = 2;

    const pubDeferred = deferred<Response>();
    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url === '/api/sites/15/publish') return pubDeferred.promise;
      return Promise.resolve(jsonRes(200, {}));
    });

    const pubPromise = siteStore.publishVersion(2);
    expect(siteStore.publishing).toBe(true);

    // User switches to a chat conversation while publish is in flight
    siteStore.resetCanvas();
    expect(siteStore.site).toBeNull();
    expect(siteStore.publishing).toBe(false);

    pubDeferred.resolve(
      jsonRes(200, { siteId: 15, currentVersion: 2, publishUrl: '/sites/7/15/' }),
    );
    const result = await pubPromise;

    expect(result).toBe(false);
    expect(siteStore.site).toBeNull();
    expect(siteStore.actionSuccess).toBeNull();
    expect(siteStore.actionError).toBeNull();
    expect(siteStore.publishing).toBe(false);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('[DEEP-2b] publishVersion() ignores stale resolution/rejection after switching to another site', async () => {
    const siteStore = useSiteStore();
    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Site 15',
      currentVersion: 1,
      previewVersion: 2,
      status: 'READY',
    };
    siteStore.activePreviewVersion = 2;

    const pub15Deferred = deferred<Response>();
    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url === '/api/sites/15/publish') return pub15Deferred.promise;
      if (url === '/api/sites/99') {
        return Promise.resolve(
          jsonRes(200, {
            id: 99,
            userId: 7,
            title: 'Site 99',
            currentVersion: 1,
            previewVersion: 1,
            publishUrl: '/sites/7/99/',
            status: 'READY',
          }),
        );
      }
      if (url === '/api/sites/99/versions') {
        return Promise.resolve(jsonRes(200, []));
      }
      return Promise.resolve(jsonRes(200, {}));
    });

    const pubPromise = siteStore.publishVersion(2);

    // Switch to another task conversation with site 99
    siteStore.hydrateFromConversation(
      {
        id: 2,
        mode: 'task',
        parentConversationId: null,
        forkFromMessageId: null,
        title: 'Conv 2',
        sessionId: 's2',
        siteId: 99,
        lastMessageAt: '',
        messageCount: 1,
      },
      null,
      {
        id: 99,
        userId: 7,
        title: 'Site 99',
        currentVersion: 1,
        previewVersion: 1,
        publishUrl: '/sites/7/99/',
        status: 'READY',
      },
      7,
    );

    pub15Deferred.resolve(
      jsonRes(200, { siteId: 15, currentVersion: 2, publishUrl: '/sites/7/15/' }),
    );
    const result = await pubPromise;

    expect(result).toBe(false);
    expect(siteStore.site?.id).toBe(99);
    expect(siteStore.site?.currentVersion).toBe(1);
    expect(siteStore.site?.publishUrl).toBe('/sites/7/99/');
    expect(siteStore.actionSuccess).toBeNull();
    expect(siteStore.actionError).toBeNull();
  });

  it('[DEEP-2c] rollbackToVersion() ignores stale resolution/rejection after resetCanvas()', async () => {
    const siteStore = useSiteStore();
    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Site 15',
      currentVersion: 2,
      previewVersion: 2,
      status: 'READY',
    };

    const rbDeferred = deferred<Response>();
    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url === '/api/sites/15/rollback') return rbDeferred.promise;
      return Promise.resolve(jsonRes(200, {}));
    });

    const rbPromise = siteStore.rollbackToVersion(1);
    expect(siteStore.rollingBack).toBe(true);

    siteStore.resetCanvas();
    expect(siteStore.rollingBack).toBe(false);

    rbDeferred.resolve(
      jsonRes(200, { siteId: 15, currentVersion: 1, publishUrl: '/sites/7/15/' }),
    );
    const result = await rbPromise;

    expect(result).toBe(false);
    expect(siteStore.site).toBeNull();
    expect(siteStore.actionSuccess).toBeNull();
    expect(siteStore.actionError).toBeNull();
    expect(siteStore.rollingBack).toBe(false);

    // Also verify stale rejection after resetCanvas()
    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Site 15',
      currentVersion: 2,
      previewVersion: 2,
      status: 'READY',
    };
    const rbErrDeferred = deferred<Response>();
    fetchMock.mockImplementationOnce(() => rbErrDeferred.promise);
    const rbErrPromise = siteStore.rollbackToVersion(1);
    siteStore.resetCanvas();
    rbErrDeferred.reject(new Error('Rollback failed late'));
    expect(await rbErrPromise).toBe(false);
    expect(siteStore.actionError).toBeNull();
  });

  it('[DEEP-3] switching to version with empty file tree clears stale fileContentError and loadingFileContent', async () => {
    const siteStore = useSiteStore();
    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Site 15',
      currentVersion: 1,
      previewVersion: 2,
      status: 'READY',
    };
    siteStore.activePreviewVersion = 2;
    siteStore.fileTreeByVersion = {
      '15:v2': [{ name: 'App.vue', path: 'src/App.vue', type: 'file' }],
    };

    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.includes('/api/sites/15/files/content?version=2')) {
        return Promise.resolve(jsonRes(500, { message: 'Read App.vue failed' }));
      }
      if (url.includes('/api/sites/15/files?version=3')) {
        return Promise.resolve(jsonRes(200, { files: [] }));
      }
      return Promise.resolve(jsonRes(404, {}));
    });

    await siteStore.loadFileTree(15, 2);
    expect(siteStore.fileContentError).toBe('Read App.vue failed');

    // Switch to v3 which has an empty file tree
    siteStore.selectPreviewVersion(3, null, 7, false);
    siteStore.setActiveTab('code');
    await flushPromises();

    expect(siteStore.currentFileTree).toEqual([]);
    expect(siteStore.fileContentError).toBeNull();
    expect(siteStore.loadingFileContent).toBe(false);

    // Also verify cached empty tree path clears stale error/loading
    siteStore.fileContentError = 'Stale error';
    siteStore.loadingFileContent = true;
    await siteStore.loadFileTree(15, 3);
    expect(siteStore.fileContentError).toBeNull();
    expect(siteStore.loadingFileContent).toBe(false);
  });

  it('[DEEP-4] stopActiveTurn() slow /stop response does not clobber switched/new active turn', async () => {
    vi.stubGlobal('EventSource', MockEventSource);

    const stop888Deferred = deferred<Response>();
    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.endsWith('/api/chat/turns')) {
        return Promise.resolve(jsonRes(200, { turnId: 888 }));
      }
      if (url.endsWith('/api/chat/turns/888/stop')) {
        return stop888Deferred.promise;
      }
      return Promise.resolve(jsonRes(200, {}));
    });

    const turnStore = useTurnStore();
    await turnStore.submitTurn(10, 'Turn on conv 10');
    expect(MockEventSource.instances).toHaveLength(1);

    const stopPromise = turnStore.stopActiveTurn();
    expect(turnStore.turnStatus).toBe('STOPPING');

    // Switch conversation & start/resume a new turn while /stop for 888 is still pending
    turnStore.detachStream();
    turnStore.resumeTurn(999, 20, 4);
    expect(MockEventSource.instances).toHaveLength(2);
    const conv20Es = MockEventSource.instances[1];
    expect(conv20Es.closed).toBe(false);

    // Old /stop settles (first test rejection, or resolution)
    stop888Deferred.resolve(jsonRes(200, { turnId: 888, status: 'STOPPED' }));
    await stopPromise;

    expect(conv20Es.closed).toBe(false);
    expect(turnStore.activeTurnId).toBe(999);
    expect(turnStore.activeConversationId).toBe(20);
    expect(turnStore.turnStatus).toBe('RUNNING');
    expect(turnStore.errorMessage).toBeNull();

    // Also verify slow /stop rejection does not clobber new turn's errorMessage/state
    const stop999Deferred = deferred<Response>();
    fetchMock.mockImplementationOnce(() => stop999Deferred.promise);
    const stop999Promise = turnStore.stopActiveTurn();
    turnStore.detachStream();
    turnStore.resumeTurn(1000, 21, 0);
    const conv21Es = MockEventSource.instances[2];

    stop999Deferred.reject(new Error('Late stop 999 failure'));
    await stop999Promise;

    expect(conv21Es.closed).toBe(false);
    expect(turnStore.activeTurnId).toBe(1000);
    expect(turnStore.turnStatus).toBe('RUNNING');
    expect(turnStore.errorMessage).toBeNull();
  });

  it('[DEEP-5] normalizeFileTree() nests flat lists containing childless directory DTOs', () => {
    const tree = normalizeFileTree({
      files: [
        { name: 'src', path: 'src', type: 'directory' },
        { name: 'empty', path: 'empty', type: 'directory' },
        { name: 'App.vue', path: 'src/App.vue', type: 'file', size: 100 },
      ],
    });

    expect(tree).toHaveLength(2);
    expect(tree[0]).toMatchObject({
      name: 'empty',
      path: 'empty',
      type: 'directory',
      children: [],
    });
    expect(tree[1]).toMatchObject({ name: 'src', path: 'src', type: 'directory' });
    expect(tree[1].children).toHaveLength(1);
    expect(tree[1].children?.[0]).toMatchObject({
      name: 'App.vue',
      path: 'src/App.vue',
      type: 'file',
      size: 100,
    });

    // Without empty directory, strictly 1 root node
    const singleRoot = normalizeFileTree({
      files: [
        { name: 'src', path: 'src', type: 'directory' },
        { name: 'App.vue', path: 'src/App.vue', type: 'file', size: 100 },
      ],
    });
    expect(singleRoot).toHaveLength(1);
    expect(singleRoot[0].children?.[0]).toMatchObject({
      name: 'App.vue',
      path: 'src/App.vue',
      type: 'file',
    });
  });

  it('[R2-1-F2] loadOlderMessages() preserves order when positive assistant message follows optimistic user message', async () => {
    const convStore = useConversationStore();
    convStore.activeConversationId = 10;
    convStore.hasMoreMessages = true;
    convStore.messages = [
      {
        id: 50,
        conversationId: 10,
        turnId: 1,
        role: 'assistant',
        blocks: [{ type: 'text', text: 'msg 50' }],
        createdAt: '',
      },
      {
        id: -1700000001,
        conversationId: 10,
        turnId: 2,
        role: 'user',
        blocks: [{ type: 'text', text: 'optimistic user' }],
        createdAt: '',
      },
      {
        id: 102,
        conversationId: 10,
        turnId: 2,
        role: 'assistant',
        blocks: [{ type: 'text', text: 'finalized assistant 102' }],
        createdAt: '',
      },
    ];

    fetchMock.mockResolvedValueOnce(
      jsonRes(200, {
        items: [
          { id: 49, role: 'assistant', blocks: [{ type: 'text', text: 'msg 49' }] },
          { id: 48, role: 'user', blocks: [{ type: 'text', text: 'msg 48' }] },
        ],
        hasMore: false,
      }),
    );

    await convStore.loadOlderMessages();

    expect(convStore.messages.map((m) => m.id)).toEqual([48, 49, 50, -1700000001, 102]);
  });

  it('[R2-2-F1] ChatStream stream-stop-btn is disabled while turnStatus is STOPPING', async () => {
    const turnStore = useTurnStore();
    turnStore.turnStatus = 'RUNNING';
    turnStore.activeTurnId = 77;
    const stopSpy = vi.spyOn(turnStore, 'stopActiveTurn').mockResolvedValue();

    const wrapper = mount(ChatStream);
    const btn = wrapper.find('[data-testid="stream-stop-btn"]');
    expect(btn.exists()).toBe(true);
    expect((btn.element as HTMLButtonElement).disabled).toBe(false);

    turnStore.turnStatus = 'STOPPING';
    await wrapper.vm.$nextTick();

    expect((btn.element as HTMLButtonElement).disabled).toBe(true);
    await btn.trigger('click');
    expect(stopSpy).not.toHaveBeenCalled();
    wrapper.unmount();
  });

  it('[R2-2-F3] turn.ts live tool_result without callId skips callId loop and matches running block by source', () => {
    const turnStore = useTurnStore();
    turnStore.handleFrame({
      id: '1',
      seq: 1,
      type: 'tool_start',
      data: {
        source: 'web-builder',
        callId: undefined as unknown as string,
        name: 'build',
      },
    });
    turnStore.handleFrame({
      id: '2',
      seq: 2,
      type: 'tool_result',
      data: {
        source: 'web-builder',
        callId: undefined as unknown as string,
        status: 'success',
        summary: 'builder ok',
      },
    });
    turnStore.handleFrame({
      id: '3',
      seq: 3,
      type: 'tool_start',
      data: {
        source: 'main',
        callId: undefined as unknown as string,
        name: 'search',
      },
    });
    turnStore.handleFrame({
      id: '4',
      seq: 4,
      type: 'tool_result',
      data: {
        source: 'main',
        callId: undefined as unknown as string,
        status: 'error',
        summary: 'main failed',
      },
    });

    expect(turnStore.streamingBlocks).toHaveLength(2);
    expect(turnStore.streamingBlocks[0]).toMatchObject({
      source: 'web-builder',
      status: 'success',
      summary: 'builder ok',
    });
    expect(turnStore.streamingBlocks[1]).toMatchObject({
      source: 'main',
      status: 'error',
      summary: 'main failed',
    });
  });

  it('[C1-R2-1] apiRequest rejects HTTP 200 non-success code envelopes with detail/error/title keys', async () => {
    fetchMock.mockResolvedValueOnce(jsonRes(200, { code: 500, detail: 'problem' }));
    await expect(apiRequest('/api/test')).rejects.toSatisfy(
      (err: unknown) =>
        err instanceof ApiError && err.message === 'problem' && err.code === 500,
    );

    fetchMock.mockResolvedValueOnce(jsonRes(200, { code: 400, error: 'bad input' }));
    await expect(apiRequest('/api/test')).rejects.toSatisfy(
      (err: unknown) =>
        err instanceof ApiError && err.message === 'bad input' && err.code === 400,
    );

    fetchMock.mockResolvedValueOnce(jsonRes(200, { code: 409, title: 'conflict' }));
    await expect(apiRequest('/api/test')).rejects.toSatisfy(
      (err: unknown) =>
        err instanceof ApiError && err.message === 'conflict' && err.code === 409,
    );
  });

  it('[C1-R2-2] authStore.hydrateSession(true) ignores slow older call settling after newer call', async () => {
    const authStore = useAuthStore();
    const firstDeferred = deferred<Response>();
    const secondDeferred = deferred<Response>();
    let calls = 0;

    fetchMock.mockImplementation(() => {
      calls += 1;
      return calls === 1 ? firstDeferred.promise : secondDeferred.promise;
    });

    const p1 = authStore.hydrateSession(true);
    const p2 = authStore.hydrateSession(true);

    secondDeferred.resolve(jsonRes(200, { id: 2, nickname: 'newerUser', email: 'newer@example.com' }));
    await p2;
    expect(authStore.user).toMatchObject({ id: 2, nickname: 'newerUser' });

    firstDeferred.resolve(jsonRes(200, { id: 1, nickname: 'olderUser', email: 'older@example.com' }));
    await p1;
    expect(authStore.user).toMatchObject({ id: 2, nickname: 'newerUser' });

    // Also test slow first call rejecting after newer call succeeded
    resetAuthHydrationCache();
    calls = 0;
    const p3Deferred = deferred<Response>();
    const p4Deferred = deferred<Response>();
    fetchMock.mockImplementation(() => {
      calls += 1;
      return calls === 1 ? p3Deferred.promise : p4Deferred.promise;
    });

    const p3 = authStore.hydrateSession(true);
    const p4 = authStore.hydrateSession(true);
    p4Deferred.resolve(jsonRes(200, { id: 4, nickname: 'freshUser', email: 'fresh@example.com' }));
    await p4;
    p3Deferred.resolve(jsonRes(401, { message: 'Unauthorized' }));
    await p3;
    expect(authStore.user).toMatchObject({ id: 4, nickname: 'freshUser' });
  });
});

describe('Iteration 3 Challenger 2 & Hardening Regression Suite', () => {
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    setActivePinia(createPinia());
    resetAuthHydrationCache();
    resetApiClientHooks();
    MockEventSource.instances = [];
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    resetAuthHydrationCache();
    resetApiClientHooks();
  });

  it('[ADV-1] useTurnStore.submitTurn() guards both resolve and reject paths with streamEpoch across conversation switch', async () => {
    vi.stubGlobal('EventSource', MockEventSource);
    const convStore = useConversationStore();
    const turnStore = useTurnStore();

    // 1. Resolve race: switch conversations while POST /api/chat/turns is in flight
    const startTurn10Deferred = deferred<Response>();
    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.endsWith('/api/chat/turns')) return startTurn10Deferred.promise;
      if (url.endsWith('/api/chat/conversations/20')) {
        return Promise.resolve(
          jsonRes(200, {
            conversation: { id: 20, mode: 'chat', title: 'Conv 20', sessionId: 'c20' },
            latestArtifact: null,
            site: null,
          }),
        );
      }
      if (url.includes('/api/chat/conversations/20/messages')) {
        return Promise.resolve(jsonRes(200, { items: [], hasMore: false }));
      }
      return Promise.resolve(jsonRes(200, {}));
    });

    const submit10Promise = turnStore.submitTurn(10, 'Hello conv 10');
    expect(turnStore.turnStatus).toBe('SUBMITTING');

    // User switches to conversation 20 (calls detachStream())
    await convStore.selectConversation(20);
    expect(convStore.activeConversationId).toBe(20);
    expect(turnStore.turnStatus).toBe('IDLE');

    // Old POST /api/chat/turns resolves late
    startTurn10Deferred.resolve(jsonRes(200, { turnId: 555 }));
    const submitted10 = await submit10Promise;

    expect(submitted10).toBe(false);
    expect(convStore.messages).toEqual([]);
    expect(turnStore.activeTurnId).toBeNull();
    expect(turnStore.activeConversationId).toBeNull();
    expect(turnStore.turnStatus).toBe('IDLE');
    expect(MockEventSource.instances).toHaveLength(0);

    // 2. Reject race: switch and resume turn 999 while POST /api/chat/turns is in flight, then reject
    const startTurn30Deferred = deferred<Response>();
    fetchMock.mockImplementationOnce(() => startTurn30Deferred.promise);
    const submit30Promise = turnStore.submitTurn(30, 'Fail conv 30');
    expect(turnStore.turnStatus).toBe('SUBMITTING');

    turnStore.detachStream();
    turnStore.resumeTurn(999, 20, 4);
    expect(MockEventSource.instances).toHaveLength(1);

    startTurn30Deferred.reject(new ApiError('Server error', 500));
    const submitted30 = await submit30Promise;

    expect(submitted30).toBe(false);
    expect(turnStore.activeTurnId).toBe(999);
    expect(turnStore.activeConversationId).toBe(20);
    expect(turnStore.turnStatus).toBe('RUNNING');
    expect(turnStore.errorMessage).toBeNull();
  });

  it('[ADV-2] useSiteStore.onArtifactReady() clears stale CodeViewer errors and loading flags', async () => {
    const siteStore = useSiteStore();
    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Site 15',
      currentVersion: null,
      previewVersion: 1,
      status: 'READY',
    };
    siteStore.activePreviewVersion = 1;
    siteStore.activeTab = 'code';
    siteStore.filesError = 'Load v1 tree failed';
    siteStore.fileContentError = 'Read v1 App.vue failed';
    siteStore.loadingFiles = true;
    siteStore.loadingFileContent = true;
    siteStore.actionError = 'Old action error';
    siteStore.publishing = true;
    siteStore.rollingBack = true;

    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url === '/api/sites/15') {
        return Promise.resolve(
          jsonRes(200, {
            id: 15,
            userId: 7,
            title: 'Site 15',
            currentVersion: null,
            previewVersion: 2,
            status: 'READY',
          }),
        );
      }
      if (url === '/api/sites/15/versions') {
        return Promise.resolve(
          jsonRes(200, [
            { version: 2, status: 'PREVIEW', createdAt: '' },
            { version: 1, status: 'PREVIEW', createdAt: '' },
          ]),
        );
      }
      return Promise.resolve(jsonRes(200, {}));
    });

    siteStore.onArtifactReady(
      {
        artifactId: 50,
        kind: 'web_app',
        status: 'ready',
        version: 2,
        previewUrl: '/sites-preview/7/15/v2/',
        meta: { siteId: 15 },
      },
      7,
    );

    expect(siteStore.activePreviewVersion).toBe(2);
    expect(siteStore.filesError).toBeNull();
    expect(siteStore.fileContentError).toBeNull();
    expect(siteStore.loadingFiles).toBe(false);
    expect(siteStore.loadingFileContent).toBe(false);
    expect(siteStore.actionError).toBeNull();
    expect(siteStore.publishing).toBe(false);
    expect(siteStore.rollingBack).toBe(false);

    await flushPromises();
    expect(siteStore.fileContentError).toBeNull();
    expect(siteStore.filesError).toBeNull();
  });

  it('[R3-2-F1] useConversationStore.loadOlderMessages() ignores late failure after switching conversations', async () => {
    const convStore = useConversationStore();
    convStore.activeConversationId = 10;
    convStore.hasMoreMessages = true;
    convStore.messages = [
      {
        id: 100,
        conversationId: 10,
        turnId: 1,
        role: 'user',
        blocks: [{ type: 'text', text: 'msg 100' }],
        createdAt: '',
      },
    ];

    const older10Deferred = deferred<Response>();
    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.includes('/api/chat/conversations/10/messages')) {
        return older10Deferred.promise;
      }
      if (url.endsWith('/api/chat/conversations/20')) {
        return Promise.resolve(
          jsonRes(200, {
            conversation: { id: 20, mode: 'chat', title: 'Conv 20', sessionId: 'c20' },
            latestArtifact: null,
            site: null,
          }),
        );
      }
      if (url.includes('/api/chat/conversations/20/messages')) {
        return Promise.resolve(jsonRes(200, { items: [], hasMore: false }));
      }
      return Promise.resolve(jsonRes(200, {}));
    });

    const loadOlderPromise = convStore.loadOlderMessages();
    expect(convStore.loadingMoreMessages).toBe(true);

    // User switches to conversation 20 while conv 10 pagination is in flight
    await convStore.selectConversation(20);
    expect(convStore.activeConversationId).toBe(20);
    expect(convStore.error).toBeNull();

    // Old conv 10 pagination fails late
    older10Deferred.resolve(jsonRes(500, { message: 'Old conv 10 pagination failed' }));
    await loadOlderPromise;

    expect(convStore.activeConversationId).toBe(20);
    expect(convStore.error).toBeNull();
    expect(convStore.loadingMoreMessages).toBe(false);
  });

  it('[C2-Caveat] draft-switch race during ensureConversationForSubmit / Composer.handleSubmit preserves switched conversation & canvas', async () => {
    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 7, nickname: 'alice' });
    authStore.hydrated = true;

    const convStore = useConversationStore();
    const siteStore = useSiteStore();
    const turnStore = useTurnStore();
    convStore.startNewDraft('chat');

    const createConvDeferred = deferred<Response>();
    let turnCalls = 0;
    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.endsWith('/api/chat/conversations')) {
        return createConvDeferred.promise;
      }
      if (url.endsWith('/api/chat/turns')) {
        turnCalls += 1;
        return Promise.resolve(jsonRes(200, { turnId: 777 }));
      }
      if (url.endsWith('/api/chat/conversations/20')) {
        return Promise.resolve(
          jsonRes(200, {
            conversation: {
              id: 20,
              mode: 'task',
              title: 'Conv 20 App',
              sessionId: 'c20',
              siteId: 99,
            },
            latestArtifact: {
              artifactId: 30,
              kind: 'web_app',
              status: 'READY',
              version: 2,
              previewUrl: '/sites-preview/7/99/v2/',
              meta: { siteId: 99 },
            },
            site: {
              id: 99,
              userId: 7,
              title: 'Site 99',
              currentVersion: 1,
              previewVersion: 2,
              status: 'READY',
            },
          }),
        );
      }
      if (url.includes('/api/chat/conversations/20/messages')) {
        return Promise.resolve(jsonRes(200, { items: [], hasMore: false }));
      }
      if (url === '/api/sites/99') {
        return Promise.resolve(
          jsonRes(200, {
            id: 99,
            userId: 7,
            title: 'Site 99',
            currentVersion: 1,
            previewVersion: 2,
            status: 'READY',
          }),
        );
      }
      if (url === '/api/sites/99/versions') {
        return Promise.resolve(jsonRes(200, []));
      }
      return Promise.resolve(jsonRes(200, {}));
    });

    const router = createAppRouter(createMemoryHistory());
    await router.push('/');
    await router.isReady();
    const replaceSpy = vi.spyOn(router, 'replace');

    const wrapper = mount(Composer, { global: { plugins: [router] } });
    const textarea = wrapper.find('[data-testid="composer-input"]');
    await textarea.setValue('Draft prompt before switch');

    await wrapper.find('[data-testid="composer-send-btn"]').trigger('click');
    expect(
      (wrapper.find('[data-testid="composer-send-btn"]').element as HTMLButtonElement).disabled,
    ).toBe(true);

    // User switches to existing web_app conversation 20 while createConversation is in flight
    await router.push('/c/20');
    await convStore.selectConversation(20);
    expect(convStore.activeConversationId).toBe(20);
    expect(siteStore.isCanvasOpen).toBe(true);
    expect(siteStore.site?.id).toBe(99);

    // Now createConversation resolves late
    createConvDeferred.resolve(
      jsonRes(200, { id: 88, mode: 'chat', title: 'Draft prompt', sessionId: 'chat-88' }),
    );
    await flushPromises();

    expect(convStore.activeConversationId).toBe(20);
    expect(convStore.activeConversation?.id).toBe(20);
    expect(siteStore.isCanvasOpen).toBe(true);
    expect(siteStore.site?.id).toBe(99);
    expect(router.currentRoute.value.fullPath).toBe('/c/20');
    expect(replaceSpy).not.toHaveBeenCalled();
    expect(turnCalls).toBe(0);
    expect(
      (wrapper.find('[data-testid="composer-send-btn"]').element as HTMLButtonElement).disabled,
    ).toBe(false);

    // Also verify createConversation rejecting after switch does not leak errorMessage
    convStore.startNewDraft('chat');
    await router.push('/');
    const createFailDeferred = deferred<Response>();
    fetchMock.mockImplementationOnce(() => createFailDeferred.promise);

    await textarea.setValue('Draft prompt that fails');
    await wrapper.find('[data-testid="composer-send-btn"]').trigger('click');
    await convStore.selectConversation(20);
    createFailDeferred.resolve(jsonRes(500, { message: 'Create draft failed' }));
    await flushPromises();

    expect(turnStore.errorMessage).toBeNull();
    expect(
      (wrapper.find('[data-testid="composer-send-btn"]').element as HTMLButtonElement).disabled,
    ).toBe(false);
    wrapper.unmount();
  });
});
