import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import { createMemoryHistory } from 'vue-router';
import ChatStream from '@/components/ChatStream.vue';
import CodeViewer from '@/components/CodeViewer.vue';
import Composer from '@/components/Composer.vue';
import PptCanvas from '@/components/ppt/PptCanvas.vue';
import ProfileDialog from '@/components/ProfileDialog.vue';
import { makeTestUser } from './helpers/user';
import WebAppCanvas from '@/components/WebAppCanvas.vue';
import { createAppRouter } from '@/router';
import { useAuthStore } from '@/stores/auth';
import { useConversationStore } from '@/stores/conversation';
import { usePptStore } from '@/stores/ppt';
import { useSelectionStore } from '@/stores/selection';
import { useSiteStore } from '@/stores/site';
import { useTurnStore } from '@/stores/turn';

describe('Dual-Canvas Visual Selection (WebAppCanvas, CodeViewer, PptCanvas, Composer, ChatStream)', () => {
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    setActivePinia(createPinia());
    fetchMock.mockReset();
    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.includes('/api/sites/15/files/content')) {
        return Promise.resolve(
          new Response(
            JSON.stringify({
              path: 'src/App.vue',
              content: '<template>\n  <button>立即预约</button>\n</template>',
            }),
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
      if (url.endsWith('/api/ppt-decks/themes')) {
        return Promise.resolve(
          new Response(JSON.stringify({ code: 0, data: [] }), {
            status: 200,
            headers: { 'Content-Type': 'application/json' },
          }),
        );
      }
      return Promise.resolve(
        new Response(JSON.stringify({}), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        }),
      );
    });
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('WebAppCanvas enables inspect toggle ONLY on latest version and disables with tooltip + exits inspectMode on older version', async () => {
    const siteStore = useSiteStore();
    const selectionStore = useSelectionStore();

    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Coffee Shop',
      currentVersion: 1,
      previewVersion: 2,
      status: 'READY',
    };
    siteStore.versions = [
      { version: 2, status: 'PREVIEW', createdAt: '2026-01-02T00:00:00Z' },
      { version: 1, status: 'ACTIVE', createdAt: '2026-01-01T00:00:00Z' },
    ];
    siteStore.activePreviewVersion = 2;
    siteStore.activePreviewUrl = '/sites-preview/7/15/v2/';
    siteStore.isCanvasOpen = true;

    const wrapper = mount(WebAppCanvas);
    const toggleBtn = wrapper.find('[data-testid="canvas-inspect-toggle"]');
    expect(toggleBtn.exists()).toBe(true);
    expect((toggleBtn.element as HTMLButtonElement).disabled).toBe(false);

    // Enable inspect mode on latest v2
    await toggleBtn.trigger('click');
    expect(selectionStore.inspectMode).toBe(true);
    expect(wrapper.find('[data-testid="inspect-hint-bar"]').exists()).toBe(true);

    // Switch to historical v1 -> inspect toggle disables, shows tooltip, and forces exit inspectMode
    siteStore.selectPreviewVersion(1, '/sites-preview/7/15/v1/', 7, true);
    await wrapper.vm.$nextTick();

    expect(siteStore.isViewingLatestVersion).toBe(false);
    expect(selectionStore.inspectMode).toBe(false);
    expect((toggleBtn.element as HTMLButtonElement).disabled).toBe(true);
    expect(toggleBtn.attributes('title')).toContain('请切回最新版以点选修改');
    expect(wrapper.find('[data-testid="inspect-hint-bar"]').exists()).toBe(false);
  });

  it('siteStore.jumpToSourceLocation opens CodeViewer, highlights target line, and keeps <pre> text pure', async () => {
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

    const wrapper = mount(CodeViewer);
    await siteStore.jumpToSourceLocation('src/App.vue', 2);
    await flushPromises();

    expect(siteStore.activeTab).toBe('code');
    expect(siteStore.selectedFilePath).toBe('src/App.vue');
    expect(siteStore.highlightedLine).toBe(2);

    const highlighted = wrapper.find('[data-highlighted="true"]');
    expect(highlighted.exists()).toBe(true);
    expect(highlighted.attributes('data-line-number')).toBe('2');
    expect(wrapper.find('[data-testid="code-highlighted-line-badge"]').text()).toBe('L2');
    expect(wrapper.find('[data-testid="code-content"]').text()).toBe(
      '<template>\n  <button>立即预约</button>\n</template>',
    );
  });

  it('PptCanvas enables block selection mode, selects a data-wa-block-id block, and renders #1 corner badge', async () => {
    const pptStore = usePptStore();
    const selectionStore = useSelectionStore();

    pptStore.deck = {
      id: 501,
      conversationId: 33,
      artifactId: 90,
      title: '季度复盘',
      themeId: 'editorial',
      status: 'READY',
      stage: 'RENDER',
      revision: 1,
      outline: null,
      slides: [
        {
          pageIndex: 2,
          title: '核心业务指标',
          status: 'READY',
          layoutTree: { type: 'block', blockId: 'blk_bullets' },
          blocks: [
            {
              id: 'blk_bullets',
              type: 'bullets',
              title: '岗位定位',
              items: ['聚焦增长转化', '提升留存率'],
            },
          ],
        },
      ],
    };
    pptStore.activePageIndex = 2;
    pptStore.isCanvasOpen = true;

    const wrapper = mount(PptCanvas);
    const toggleBtn = wrapper.find('[data-testid="ppt-inspect-toggle"]');
    expect(toggleBtn.exists()).toBe(true);

    await toggleBtn.trigger('click');
    expect(selectionStore.inspectMode).toBe(true);
    expect(wrapper.find('[data-testid="ppt-inspect-hint-bar"]').exists()).toBe(true);

    // Click block on main stage (last PptSlideRenderer is main stage, first is compact thumbnail)
    const stageBlocks = wrapper.findAll('[data-wa-block-id="blk_bullets"]');
    await stageBlocks[stageBlocks.length - 1].trigger('click');

    expect(selectionStore.targets).toHaveLength(1);
    expect(selectionStore.targets[0]).toMatchObject({
      kind: 'ppt_block',
      deckId: 501,
      pageIndex: 2,
      blockId: 'blk_bullets',
      blockType: 'bullets',
    });
    expect(wrapper.find('[data-testid="ppt-block-badge-blk_bullets"]').text()).toBe('#1');
    expect(wrapper.text()).not.toContain('Epsilon Presentation Studio');
  });

  it('Composer renders removable selection chips, jumps to source/PPT on click, submits selections, and clears after send', async () => {
    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 7, nickname: 'alice' });
    authStore.hydrated = true;

    const convStore = useConversationStore();
    convStore.activeConversationId = 12;
    convStore.activeConversation = {
      id: 12,
      mode: 'web_app',
      parentConversationId: null,
      forkFromMessageId: null,
      title: 'Coffee Shop',
      sessionId: 'chat-12',
      lastMessageAt: '2026-01-01T00:00:00Z',
      messageCount: 1,
    };

    const siteStore = useSiteStore();
    const jumpSpy = vi.spyOn(siteStore, 'jumpToSourceLocation').mockResolvedValue();
    const turnStore = useTurnStore();
    const submitSpy = vi.spyOn(turnStore, 'submitTurn').mockResolvedValue(true);

    const selectionStore = useSelectionStore();
    selectionStore.setInspectMode(true);
    selectionStore.addTarget({
      kind: 'web_element',
      siteId: 15,
      version: 2,
      filePath: 'src/components/PricingCard.vue',
      line: 18,
      column: 5,
      tagName: 'button',
      selector: 'button.cta',
      textSnippet: '立即预约',
      htmlSnippet: '<button class="cta">立即预约</button>',
      computedStyles: { color: '#fff' },
    });

    const router = createAppRouter(createMemoryHistory());
    await router.push('/c/12');
    await router.isReady();

    const wrapper = mount(Composer, { global: { plugins: [router] } });
    expect(wrapper.find('[data-testid="selection-chip-bar"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="selection-chip-1"]').text()).toContain('PricingCard.vue:18');

    // Clicking chip jumps to source line
    await wrapper.find('[data-testid="selection-chip-jump-1"]').trigger('click');
    expect(jumpSpy).toHaveBeenCalledWith('src/components/PricingCard.vue', 18);

    // Submit turn passes selections and clears selectionStore + inspectMode
    await wrapper.find('[data-testid="composer-input"]').setValue('把这个按钮改成深青色');
    await wrapper.find('[data-testid="composer-send-btn"]').trigger('click');
    await flushPromises();

    expect(submitSpy).toHaveBeenCalledWith(
      12,
      '把这个按钮改成深青色',
      expect.objectContaining({
        selections: expect.arrayContaining([
          expect.objectContaining({
            kind: 'web_element',
            filePath: 'src/components/PricingCard.vue',
            line: 18,
          }),
        ]),
      }),
    );
    expect(selectionStore.targets).toHaveLength(0);
    expect(selectionStore.inspectMode).toBe(false);
  });

  it('ChatStream renders persisted selection blocks on user bubbles as compact clickable read-only chips', async () => {
    const convStore = useConversationStore();
    const siteStore = useSiteStore();
    const jumpSpy = vi.spyOn(siteStore, 'jumpToSourceLocation').mockResolvedValue();

    convStore.activeConversationId = 12;
    convStore.activeConversation = {
      id: 12,
      mode: 'web_app',
      parentConversationId: null,
      forkFromMessageId: null,
      title: 'Coffee Shop',
      sessionId: 'chat-12',
      lastMessageAt: '2026-01-01T00:00:00Z',
      messageCount: 1,
    };
    convStore.messages = [
      {
        id: 101,
        conversationId: 12,
        turnId: 50,
        role: 'user',
        blocks: [
          {
            type: 'attachment',
            items: [
              {
                artifactId: 88,
                filename: '蒙程-个人简历.pdf',
                contentType: 'application/pdf',
                sizeBytes: 204800,
              },
            ],
          },
          {
            type: 'selection',
            items: [
              {
                kind: 'web_element',
                siteId: 15,
                version: 2,
                filePath: 'src/components/PricingCard.vue',
                line: 18,
                column: 5,
                tagName: 'button',
                selector: 'button.cta',
                textSnippet: '立即预约',
                htmlSnippet: '<button class="cta">立即预约</button>',
                computedStyles: {},
              },
            ],
          },
          { type: 'text', text: '把按钮改成渐变青色' },
        ],
        createdAt: '2026-01-01T00:00:00Z',
      },
    ];

    const wrapper = mount(ChatStream);
    const attBar = wrapper.find('[data-testid="user-attachment-chips"]');
    expect(attBar.exists()).toBe(true);
    expect(attBar.text()).toContain('蒙程-个人简历.pdf');
    expect(attBar.text()).toContain('200.0 KB');

    const chipBar = wrapper.find('[data-testid="user-selection-chips"]');
    expect(chipBar.exists()).toBe(true);
    expect(chipBar.text()).toContain('PricingCard.vue:18');
    expect(chipBar.text()).toContain('立即预约');

    await wrapper.find('[data-testid="history-selection-chip-1"]').trigger('click');
    expect(jumpSpy).toHaveBeenCalledWith('src/components/PricingCard.vue', 18);
  });

  it('ChatStream renders cleanly when a persisted web_element selection omits textSnippet (e.g. clicked <svg>)', () => {
    const convStore = useConversationStore();
    convStore.activeConversationId = 21;
    convStore.activeConversation = {
      id: 21,
      mode: 'web_app',
      parentConversationId: null,
      forkFromMessageId: null,
      title: '摄影作品集',
      sessionId: 'chat-21',
      lastMessageAt: '2026-11-28T13:52:28Z',
      messageCount: 1,
    };
    convStore.messages = [
      {
        id: 135,
        conversationId: 21,
        turnId: 99,
        role: 'user',
        blocks: [
          {
            type: 'selection',
            items: [
              {
                kind: 'web_element',
                siteId: 14,
                version: 1,
                tagName: 'svg',
                selector: '#hero > svg',
              } as unknown as import('@/types/selection').VisualSelectionTarget,
            ],
          },
          { type: 'text', text: '把这个删除' },
        ],
        createdAt: '2026-11-28T13:51:36Z',
      },
    ];

    const wrapper = mount(ChatStream);
    expect(wrapper.find('[data-testid="chat-stream"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('把这个删除');
    expect(wrapper.find('[data-testid="history-selection-chip-1"]').exists()).toBe(true);
  });

  it('ProfileDialog supports click-to-upload avatar and User-level long-term memory editing & daily deletion without account delete button', async () => {
    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 2, nickname: 'mengcheng', avatarUrl: '/api/files/view/avatars/a.png' });

    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.endsWith('/api/users/memory')) {
        return Promise.resolve(
          new Response(
            JSON.stringify({
              code: 0,
              data: {
                content: '- 偏好 Java 21',
                maxChars: 32768,
                updatedAt: '2026-11-28T14:00:00Z',
                dailyFiles: [
                  { filename: '2026-11-28.md', date: '2026-11-28', content: '讨论 PPT 配图', updatedAt: '2026-11-28T14:00:00Z' },
                ],
              },
            }),
            { status: 200, headers: { 'Content-Type': 'application/json' } },
          ),
        );
      }
      if (url.endsWith('/api/users/memory/update')) {
        return Promise.resolve(
          new Response(
            JSON.stringify({
              code: 0,
              data: {
                content: '- 偏好 Java 21 与 Vue 3',
                maxChars: 32768,
                updatedAt: '2026-11-28T14:05:00Z',
                dailyFiles: [
                  { filename: '2026-11-28.md', date: '2026-11-28', content: '讨论 PPT 配图', updatedAt: '2026-11-28T14:00:00Z' },
                ],
              },
            }),
            { status: 200, headers: { 'Content-Type': 'application/json' } },
          ),
        );
      }
      if (url.endsWith('/api/users/memory/daily/delete')) {
        return Promise.resolve(
          new Response(
            JSON.stringify({
              code: 0,
              data: {
                content: '- 偏好 Java 21 与 Vue 3',
                maxChars: 32768,
                updatedAt: '2026-11-28T14:05:00Z',
                dailyFiles: [],
              },
            }),
            { status: 200, headers: { 'Content-Type': 'application/json' } },
          ),
        );
      }
      return Promise.resolve(new Response(JSON.stringify({}), { status: 200 }));
    });

    const wrapper = mount(ProfileDialog, {
      props: { open: true },
      global: { stubs: { Teleport: true } },
    });

    // Basic tab: clickable avatar button exists, no account deletion button
    expect(wrapper.find('[data-testid="profile-avatar-btn"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="profile-delete-btn"]').exists()).toBe(false);

    // Switch to Long-Term Memory tab
    await wrapper.find('[data-testid="profile-tab-memory"]').trigger('click');
    await flushPromises();

    const editor = wrapper.find('[data-testid="memory-content-textarea"]');
    expect((editor.element as HTMLTextAreaElement).value).toBe('- 偏好 Java 21');

    await editor.setValue('- 偏好 Java 21 与 Vue 3');
    await wrapper.find('[data-testid="memory-save-btn"]').trigger('click');
    await flushPromises();
    expect(wrapper.text()).toContain('长期记忆已保存');

    // Expand daily memories and delete one entry
    await wrapper.find('[data-testid="daily-memory-toggle"]').trigger('click');
    expect(wrapper.find('[data-testid="daily-memory-item-2026-11-28.md"]').exists()).toBe(true);
    await wrapper.find('[data-testid="daily-memory-delete-2026-11-28.md"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="daily-memory-item-2026-11-28.md"]').exists()).toBe(false);
  });
});
