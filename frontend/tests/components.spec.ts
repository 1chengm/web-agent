import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import ChatStream from '@/components/ChatStream.vue';
import CodeViewer from '@/components/CodeViewer.vue';
import VersionCard from '@/components/VersionCard.vue';
import WebAppCanvas from '@/components/WebAppCanvas.vue';
import { useAuthStore } from '@/stores/auth';
import { useConversationStore } from '@/stores/conversation';
import { useSiteStore } from '@/stores/site';
import { useTurnStore } from '@/stores/turn';
import { makeTestUser } from './helpers/user';

describe('Components: ChatStream, VersionCard, WebAppCanvas, CodeViewer (Features #29–#30)', () => {
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    setActivePinia(createPinia());
    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.includes('/api/sites/15/files/content')) {
        return Promise.resolve(
          new Response(
            JSON.stringify({ path: 'src/App.vue', content: '<template>ok</template>' }),
            { status: 200, headers: { 'Content-Type': 'application/json' } },
          ),
        );
      }
      if (url.includes('/api/sites/15/files')) {
        return Promise.resolve(
          new Response(
            JSON.stringify({
              tree: [{ name: 'App.vue', path: 'src/App.vue', type: 'file' }],
            }),
            { status: 200, headers: { 'Content-Type': 'application/json' } },
          ),
        );
      }
      return Promise.resolve(
        new Response('<html><body>preview</body></html>', {
          status: 200,
          headers: { 'Content-Type': 'text/html' },
        }),
      );
    });
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('ChatStream renders fork divider for inherited messages, source-grouped activity cards, Stop button, and clickable VersionCards', async () => {
    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 7, nickname: 'alice' });

    const convStore = useConversationStore();
    convStore.activeConversationId = 25;
    convStore.activeConversation = {
      id: 25,
      mode: 'web_app',
      parentConversationId: 10,
      forkFromMessageId: 1,
      title: '咖啡馆官网',
      sessionId: 'chat-25',
      lastMessageAt: '2026-01-01T00:00:00Z',
      messageCount: 2,
    };
    convStore.messages = [
      {
        id: 1,
        conversationId: 25,
        turnId: null,
        role: 'user',
        inherited: true,
        blocks: [{ type: 'text', text: '做一个精品咖啡馆官网' }],
        createdAt: '2026-01-01T00:00:00Z',
      },
      {
        id: 2,
        conversationId: 25,
        turnId: 100,
        role: 'assistant',
        inherited: false,
        blocks: [
          { type: 'status', source: 'web-builder', text: '正在构建…' },
          {
            type: 'tool_call',
            source: 'web-builder',
            callId: 'c1',
            name: 'execute',
            status: 'success',
            summary: 'built in 2.1s',
          },
          {
            type: 'artifact',
            artifactId: 40,
            kind: 'web_app',
            status: 'ready',
            title: '咖啡馆 v1',
            siteId: 15,
            version: 1,
            previewUrl: '/sites-preview/7/15/v1/',
          },
          {
            type: 'artifact',
            artifactId: 41,
            kind: 'web_app',
            status: 'ready',
            title: '咖啡馆 v2',
            siteId: 15,
            version: 2,
            previewUrl: '/sites-preview/7/15/v2/',
          },
        ],
        createdAt: '2026-01-01T00:00:00Z',
      },
    ];

    const siteStore = useSiteStore();
    siteStore.site = {
      id: 15,
      userId: 7,
      title: '咖啡馆官网',
      currentVersion: 1,
      previewVersion: 2,
      status: 'READY',
    };
    siteStore.activePreviewVersion = 2;
    siteStore.activePreviewUrl = '/sites-preview/7/15/v2/';
    siteStore.isCanvasOpen = true;

    const turnStore = useTurnStore();
    turnStore.turnStatus = 'RUNNING';
    turnStore.activeTurnId = 101;
    turnStore.liveStatus = { source: 'web-builder', text: '生成新版本中…' };

    const wrapper = mount(ChatStream);

    // Old seedContext banner is gone; minimal fork divider renders below inherited message
    expect(wrapper.find('[data-testid="fork-context-banner"]').exists()).toBe(false);
    const divider = wrapper.find('[data-testid="fork-divider"]');
    expect(divider.exists()).toBe(true);
    expect(divider.text()).toContain('从会话 #10 分叉至此');

    // web-builder source badge & stop button
    expect(wrapper.find('[data-testid="activity-group-web-builder"]').text()).toContain(
      'web-builder',
    );
    expect(wrapper.find('[data-testid="stream-stop-btn"]').exists()).toBe(true);

    // Click historical v1 VersionCard while v2 is active
    await wrapper.find('[data-testid="version-card-v1"]').trigger('click');
    expect(siteStore.activePreviewVersion).toBe(1);
    expect(siteStore.activePreviewUrl).toBe('/sites-preview/7/15/v1/');
  });

  it('ChatStream renders inline edit button ONLY on the last user message and submits via editLastTurn', async () => {
    const convStore = useConversationStore();
    const turnStore = useTurnStore();
    convStore.activeConversationId = 30;
    convStore.activeConversation = {
      id: 30,
      mode: 'chat',
      parentConversationId: null,
      forkFromMessageId: null,
      title: '多轮对话',
      sessionId: 'chat-30',
      lastMessageAt: '2026-01-01T00:00:00Z',
      messageCount: 4,
    };
    convStore.messages = [
      {
        id: 10,
        conversationId: 30,
        turnId: 1,
        role: 'user',
        blocks: [{ type: 'text', text: '第一轮问题' }],
        createdAt: '2026-01-01T00:00:00Z',
      },
      {
        id: 11,
        conversationId: 30,
        turnId: 1,
        role: 'assistant',
        blocks: [{ type: 'text', text: '第一轮回答' }],
        createdAt: '2026-01-01T00:00:00Z',
      },
      {
        id: 12,
        conversationId: 30,
        turnId: 2,
        role: 'user',
        blocks: [{ type: 'text', text: '第二轮原始问题' }],
        createdAt: '2026-01-01T00:00:00Z',
      },
      {
        id: 13,
        conversationId: 30,
        turnId: 2,
        role: 'assistant',
        blocks: [{ type: 'text', text: '第二轮旧回答' }],
        createdAt: '2026-01-01T00:00:00Z',
      },
    ];

    const editSpy = vi.spyOn(turnStore, 'editLastTurn').mockResolvedValue(true);
    const wrapper = mount(ChatStream);

    // Strictly only 1 edit button (on the last user message, NOT on earlier user messages)
    const editBtns = wrapper.findAll('[data-testid="edit-last-user-msg-btn"]');
    expect(editBtns).toHaveLength(1);

    await editBtns[0].trigger('click');
    const textarea = wrapper.find('[data-testid="edit-last-user-textarea"]');
    expect(textarea.exists()).toBe(true);
    expect((textarea.element as HTMLTextAreaElement).value).toBe('第二轮原始问题');

    await textarea.setValue('第二轮修改后的问题');
    await wrapper.find('[data-testid="edit-last-user-submit-btn"]').trigger('click');

    expect(editSpy).toHaveBeenCalledWith(30, '第二轮修改后的问题', 12);
    expect(wrapper.find('[data-testid="edit-last-user-textarea"]').exists()).toBe(false);
  });

  it('VersionCard highlights active preview and published badges', () => {
    const wrapper = mount(VersionCard, {
      props: {
        block: {
          type: 'artifact',
          artifactId: 42,
          kind: 'web_app',
          status: 'ready',
          title: 'My Site',
          version: 3,
          previewUrl: '/sites-preview/7/15/v3/',
        },
        activeVersion: 3,
        publishedVersion: 3,
      },
    });
    expect(wrapper.text()).toContain('v3');
    expect(wrapper.text()).toContain('当前预览');
    expect(wrapper.text()).toContain('已发布');
  });

  it('VersionCard renders PPT outline card as clickable even while generating', async () => {
    const wrapper = mount(VersionCard, {
      props: {
        block: {
          type: 'artifact',
          artifactId: 91,
          kind: 'ppt',
          status: 'generating',
          title: '产品年度规划',
          meta: { stage: 'outline', deckStatus: 'OUTLINE_DRAFT', deckId: 50 },
        },
      },
    });
    expect(wrapper.text()).toContain('产品年度规划');
    expect(wrapper.text()).toContain('大纲待确认');
    const btn = wrapper.find('[data-testid="ppt-artifact-card-91"]');
    expect((btn.element as HTMLButtonElement).disabled).toBe(false);
    await btn.trigger('click');
    expect(wrapper.emitted('preview')).toBeTruthy();
  });

  it('WebAppCanvas renders sandboxed preview iframe, switches to Code tab, and triggers Publish/Rollback', async () => {
    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 7, nickname: 'alice' });

    const siteStore = useSiteStore();
    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Coffee Shop',
      currentVersion: 1,
      previewVersion: 2,
      status: 'READY',
      publishUrl: '/sites/7/15/',
    };
    siteStore.versions = [
      { version: 2, status: 'PREVIEW', createdAt: '2026-01-02T00:00:00Z' },
      { version: 1, status: 'ACTIVE', createdAt: '2026-01-01T00:00:00Z' },
    ];
    siteStore.activePreviewVersion = 2;
    siteStore.activePreviewUrl = '/sites-preview/7/15/v2/';
    siteStore.isCanvasOpen = true;

    const publishSpy = vi.spyOn(siteStore, 'publishVersion').mockResolvedValue(true);
    const rollbackSpy = vi.spyOn(siteStore, 'rollbackToVersion').mockResolvedValue(true);
    const downloadSpy = vi.spyOn(siteStore, 'downloadSourceZip').mockResolvedValue(true);

    const wrapper = mount(WebAppCanvas);

    // Version selector custom dropdown switches preview version cleanly
    await wrapper.find('[data-testid="version-selector"]').trigger('click');
    expect(wrapper.find('[data-testid="version-menu"]').exists()).toBe(true);
    await wrapper.find('[data-testid="version-option-v1"]').trigger('click');
    expect(siteStore.activePreviewVersion).toBe(1);
    expect(siteStore.activePreviewUrl).toBe('/sites-preview/7/15/v1/');
    // Switch back to v2 for subsequent checks
    await wrapper.find('[data-testid="version-selector"]').trigger('click');
    await wrapper.find('[data-testid="version-option-v2"]').trigger('click');
    expect(siteStore.activePreviewVersion).toBe(2);

    // Download source button sits to the left of published-link and triggers downloadSourceZip
    const downloadBtn = wrapper.find('[data-testid="download-source-btn"]');
    expect(downloadBtn.exists()).toBe(true);
    await downloadBtn.trigger('click');
    expect(downloadSpy).toHaveBeenCalledTimes(1);

    // Preview iframe checks
    const iframe = wrapper.find('[data-testid="preview-iframe"]');
    expect(iframe.exists()).toBe(true);
    expect(iframe.attributes('src')).toBe('/sites-preview/7/15/v2/');
    expect(iframe.attributes('sandbox')).toBe(
      'allow-scripts allow-same-origin allow-forms allow-downloads',
    );

    // Refresh increments nonce
    await wrapper.find('[data-testid="refresh-preview-btn"]').trigger('click');
    expect(siteStore.previewRefreshNonce).toBe(1);

    // Published badge & live link
    expect(wrapper.find('[data-testid="published-badge"]').text()).toContain('已发布 v1');
    expect(wrapper.find('[data-testid="published-link"]').attributes('href')).toBe(
      '/sites/7/15/',
    );

    // Publish button
    await wrapper.find('[data-testid="publish-btn"]').trigger('click');
    expect(publishSpy).toHaveBeenCalledTimes(1);

    // Rollback dropdown
    await wrapper.find('[data-testid="rollback-trigger"]').trigger('click');
    await wrapper.find('[data-testid="rollback-option-v1"]').trigger('click');
    expect(rollbackSpy).toHaveBeenCalledWith(1);

    // Switch to Code tab and verify lazy file tree + file read API invocation
    await wrapper.find('[data-testid="tab-code"]').trigger('click');
    expect(siteStore.activeTab).toBe('code');
    expect(wrapper.findComponent(CodeViewer).exists()).toBe(true);
    await vi.waitFor(() => {
      expect(
        fetchMock.mock.calls.some(([url]) =>
          String(url).includes('/api/sites/15/files?version=2'),
        ),
      ).toBe(true);
      expect(wrapper.find('[data-testid="code-content"]').text()).toContain(
        '<template>ok</template>',
      );
    });
  });

  it('CodeViewer displays nested file tree and read-only source content', async () => {
    const siteStore = useSiteStore();
    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Coffee Shop',
      currentVersion: 1,
      previewVersion: 2,
      status: 'READY',
    };
    siteStore.activePreviewVersion = 2;
    siteStore.fileTreeByVersion = {
      '15:v2': [
        {
          name: 'src',
          path: 'src',
          type: 'directory',
          children: [
            { name: 'App.vue', path: 'src/App.vue', type: 'file' },
          ],
        },
      ],
    };
    siteStore.selectedFilePathByVersion = { '15:v2': 'src/App.vue' };
    siteStore.fileContentCache = {
      '15:v2:src/App.vue': '<template><h1>Coffee</h1></template>',
    };

    const selectSpy = vi.spyOn(siteStore, 'selectFile').mockResolvedValue();
    const wrapper = mount(CodeViewer);

    expect(wrapper.find('[data-testid="code-content"]').text()).toContain(
      '<template><h1>Coffee</h1></template>',
    );
    await wrapper.find('[data-testid="tree-node-src/App.vue"]').trigger('click');
    expect(selectSpy).toHaveBeenCalledWith('src/App.vue');
  });
});
