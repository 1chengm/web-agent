import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import { createMemoryHistory } from 'vue-router';
import Composer from '@/components/Composer.vue';
import Sidebar from '@/components/Sidebar.vue';
import WorkspaceView from '@/views/WorkspaceView.vue';
import { createAppRouter } from '@/router';
import { useAuthStore } from '@/stores/auth';
import { useConversationStore } from '@/stores/conversation';
import { usePptStore } from '@/stores/ppt';
import { useSiteStore } from '@/stores/site';
import { useTurnStore } from '@/stores/turn';
import { makeTestUser } from './helpers/user';

describe('Sidebar, Composer & WorkspaceView Layout (Features #27–#28)', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        new Response('<html><body>preview</body></html>', {
          status: 200,
          headers: { 'Content-Type': 'text/html' },
        }),
      ),
    );
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('Sidebar renders clean single new-chat pill, overflow action menu with cross-mode fork submenu, and removes footer logout button', async () => {
    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 7, nickname: 'alice' });
    authStore.hydrated = true;

    const convStore = useConversationStore();
    convStore.conversations = [
      {
        id: 1,
        mode: 'chat',
        parentConversationId: null,
        forkFromMessageId: null,
        title: '普通问答',
        sessionId: 'chat-1',
        lastMessageAt: '2026-01-01T00:00:00Z',
        messageCount: 2,
      },
      {
        id: 2,
        mode: 'task',
        parentConversationId: 1,
        forkFromMessageId: 10,
        title: '咖啡馆官网',
        sessionId: 'chat-2',
        lastMessageAt: '2026-01-01T00:00:00Z',
        messageCount: 1,
      },
    ];

    const forkSpy = vi.spyOn(convStore, 'forkConversationById').mockResolvedValue({
      id: 99,
      mode: 'chat',
      parentConversationId: 1,
      forkFromMessageId: 12,
      title: '普通问答 （分支）',
      sessionId: 'chat-99',
      lastMessageAt: '2026-01-02T00:00:00Z',
      messageCount: 2,
    });
    const promoteSpy = vi.spyOn(convStore, 'promoteConversationById').mockImplementation(async (_id, opts) => ({
      id: opts.targetMode === 'task' ? 100 : 101,
      mode: opts.targetMode,
      parentConversationId: 1,
      forkFromMessageId: 12,
      title: `普通问答（${opts.targetMode}）`,
      sessionId: `chat-${opts.targetMode}`,
      lastMessageAt: '2026-01-02T00:00:00Z',
      messageCount: 2,
    }));

    const wrapper = mount(Sidebar);
    expect(wrapper.text()).toContain('Epsilon');
    expect(wrapper.text()).not.toContain('Web-Agent');
    expect(wrapper.find('[data-testid="conv-item-1"]').text()).toContain('普通问答');
    expect(wrapper.find('[data-testid="conv-item-2"]').text()).toContain('咖啡馆官网');
    // Sidebar no longer exposes separate '应用', M4 placeholders, bare delete button, or footer logout button
    expect(wrapper.find('[data-testid="new-webapp-btn"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="future-mode-ppt"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="future-mode-research"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="delete-conv-btn-1"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="logout-btn"]').exists()).toBe(false);

    // Open overflow action menu on conv 1 (chat) -> expand fork submenu -> fork to chat
    const moreBtn = wrapper.find('[data-testid="conv-more-btn-1"]');
    expect(moreBtn.exists()).toBe(true);
    await moreBtn.trigger('click');
    const menu = wrapper.find('[data-testid="conv-action-menu"]');
    expect(menu.exists()).toBe(true);
    await wrapper.find('[data-testid="menu-fork-conv-btn"]').trigger('click');
    expect(wrapper.find('[data-testid="menu-fork-submenu"]').exists()).toBe(true);
    await wrapper.find('[data-testid="menu-fork-chat-btn"]').trigger('click');
    expect(forkSpy).toHaveBeenCalledWith(1);
    expect(wrapper.emitted('select-conversation')?.[0]).toEqual([99]);

    // Fork chat -> Task (Work) mode
    await moreBtn.trigger('click');
    await wrapper.find('[data-testid="menu-fork-conv-btn"]').trigger('click');
    await wrapper.find('[data-testid="menu-fork-task-btn"]').trigger('click');
    expect(promoteSpy).toHaveBeenCalledWith(1, { targetMode: 'task' });
    expect(wrapper.emitted('select-conversation')?.[1]).toEqual([100]);

    // Fork chat -> PPT mode
    await moreBtn.trigger('click');
    await wrapper.find('[data-testid="menu-fork-conv-btn"]').trigger('click');
    await wrapper.find('[data-testid="menu-fork-ppt-btn"]').trigger('click');
    expect(promoteSpy).toHaveBeenCalledWith(1, { targetMode: 'ppt' });
    expect(wrapper.emitted('select-conversation')?.[2]).toEqual([101]);

    // Open overflow menu on conv 2 (task mode) -> Fork is hidden, delete dialog opens cleanly
    await wrapper.find('[data-testid="conv-more-btn-2"]').trigger('click');
    expect(wrapper.find('[data-testid="menu-fork-conv-btn"]').exists()).toBe(false);
    await wrapper.find('[data-testid="menu-delete-conv-btn"]').trigger('click');
    expect(wrapper.find('[data-testid="delete-conv-dialog"]').text()).toContain('咖啡馆官网');
  });

  it('WorkspaceView uses centered full-width layout in chat mode and split layout when WebAppCanvas is open', async () => {
    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 7, nickname: 'alice' });
    authStore.hydrated = true;

    const convStore = useConversationStore();
    vi.spyOn(convStore, 'loadConversations').mockResolvedValue([]);

    const siteStore = useSiteStore();
    const router = createAppRouter(createMemoryHistory());
    await router.push('/');
    await router.isReady();

    const wrapper = mount(WorkspaceView, {
      global: { plugins: [router] },
    });

    const chatPane = wrapper.find('[data-testid="chat-pane"]');
    expect(chatPane.classes()).toContain('flex-1');
    expect(chatPane.classes()).toContain('min-w-0');
    expect(wrapper.find('[data-testid="webapp-canvas"]').exists()).toBe(false);

    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Demo Site',
      currentVersion: null,
      previewVersion: 1,
      status: 'READY',
    };
    siteStore.activePreviewVersion = 1;
    siteStore.activePreviewUrl = '/sites-preview/7/15/v1/';
    siteStore.isCanvasOpen = true;
    await wrapper.vm.$nextTick();

    expect(wrapper.find('[data-testid="webapp-canvas"]').exists()).toBe(true);
    expect(chatPane.classes()).toContain('lg:w-[var(--wa-chat-split-width,40%)]');
    const splitHandle = wrapper.find('[data-testid="canvas-split-handle"]');
    expect(splitHandle.exists()).toBe(true);
    await splitHandle.trigger('keydown', { key: 'ArrowRight' });
    expect(chatPane.attributes('style')).toContain('--wa-chat-split-width: 42%');
    await splitHandle.trigger('dblclick');
    expect(chatPane.attributes('style')).toContain('--wa-chat-split-width: 40%');

    // Polymorphic ArtifactCanvas switches cleanly to PptCanvas when in PPT mode
    siteStore.resetCanvas();
    convStore.selectedDraftMode = 'ppt';
    const pptStore = usePptStore();
    pptStore.deck = {
      id: 300,
      conversationId: 12,
      artifactId: 91,
      title: '演示文稿测试',
      themeId: 'editorial',
      status: 'OUTLINE_DRAFT',
      stage: 'OUTLINE',
      revision: 1,
      outline: {
        title: '演示文稿测试',
        slides: [{ pageIndex: 1, title: '封面', keyPoints: ['要点一'] }],
      },
      slides: [],
    };
    pptStore.isCanvasOpen = true;
    await wrapper.vm.$nextTick();

    expect(wrapper.find('[data-testid="ppt-canvas"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="ppt-outline-editor"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="webapp-canvas"]').exists()).toBe(false);
    expect(chatPane.classes()).toContain('lg:w-[var(--wa-chat-split-width,40%)]');
  });

  it('Composer toggles draft mode capsules, hides removed cross-mode fork buttons, swaps Send/Stop, guards IME, and preserves input on 409', async () => {
    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 7, nickname: 'alice' });
    authStore.hydrated = true;

    const convStore = useConversationStore();
    const turnStore = useTurnStore();
    const router = createAppRouter(createMemoryHistory());
    await router.push('/');
    await router.isReady();

    const wrapper = mount(Composer, {
      global: { plugins: [router] },
    });

    // Deep thinking and web search both default ON and toggle cleanly
    const thinkingBtn = wrapper.find('[data-testid="toggle-thinking-btn"]');
    const webSearchBtn = wrapper.find('[data-testid="toggle-web-search-btn"]');
    expect(thinkingBtn.exists()).toBe(true);
    expect(thinkingBtn.attributes('aria-pressed')).toBe('true');
    expect(webSearchBtn.exists()).toBe(true);
    expect(webSearchBtn.attributes('aria-pressed')).toBe('true');
    await thinkingBtn.trigger('click');
    expect(turnStore.enableThinking).toBe(false);
    await thinkingBtn.trigger('click');
    expect(turnStore.enableThinking).toBe(true);
    await webSearchBtn.trigger('click');
    expect(turnStore.enableWebSearch).toBe(false);
    await webSearchBtn.trigger('click');
    expect(turnStore.enableWebSearch).toBe(true);

    // Draft capsules (task and PPT are both enabled; deep_research remains upcoming)
    await wrapper.find('[data-testid="mode-capsule-task"]').trigger('click');
    expect(convStore.selectedDraftMode).toBe('task');
    expect(wrapper.find('[data-testid="ppt-upload-btn"]').exists()).toBe(true);
    const pptCapsule = wrapper.find('[data-testid="mode-capsule-ppt"]');
    expect((pptCapsule.element as HTMLButtonElement).disabled).toBe(false);
    await pptCapsule.trigger('click');
    expect(convStore.selectedDraftMode).toBe('ppt');
    expect(wrapper.find('[data-testid="ppt-upload-btn"]').exists()).toBe(true);
    // Toggle back to task for remaining assertions
    await wrapper.find('[data-testid="mode-capsule-task"]').trigger('click');
    expect(convStore.selectedDraftMode).toBe('task');
    expect(
      (wrapper.find('[data-testid="mode-capsule-deep_research"]').element as HTMLButtonElement)
        .disabled,
    ).toBe(true);

    // IME composition Enter guard
    const textarea = wrapper.find('[data-testid="composer-input"]');
    await textarea.setValue('你好');
    const submitSpy = vi.spyOn(turnStore, 'submitTurn').mockResolvedValue(false);
    vi.spyOn(convStore, 'ensureConversationForSubmit').mockResolvedValue({
      id: 10,
      mode: 'task',
      parentConversationId: null,
      forkFromMessageId: null,
      title: '你好',
      sessionId: 'chat-10',
      lastMessageAt: '2026-01-01T00:00:00Z',
      messageCount: 0,
    });

    await textarea.trigger('compositionstart');
    await textarea.trigger('keydown', { key: 'Enter' });
    expect(submitSpy).not.toHaveBeenCalled();

    // 409 / failure preserves draft input
    await textarea.trigger('compositionend');
    turnStore.errorMessage = 'Active turn conflict (409)';
    await wrapper.find('[data-testid="composer-send-btn"]').trigger('click');
    await wrapper.vm.$nextTick();
    expect((textarea.element as HTMLTextAreaElement).value).toBe('你好');
    expect(wrapper.find('[data-testid="turn-error-banner"]').text()).toContain('409');

    // Stop button during RUNNING
    turnStore.turnStatus = 'RUNNING';
    turnStore.activeTurnId = 88;
    const stopSpy = vi.spyOn(turnStore, 'stopActiveTurn').mockResolvedValue();
    await wrapper.vm.$nextTick();

    const stopBtn = wrapper.find('[data-testid="composer-stop-btn"]');
    expect(stopBtn.exists()).toBe(true);
    await stopBtn.trigger('click');
    expect(stopSpy).toHaveBeenCalledTimes(1);

    // Cross-mode fork buttons removed from composer in active chat & web_app conversations
    turnStore.turnStatus = 'IDLE';
    convStore.activeConversation = {
      id: 10,
      mode: 'chat',
      parentConversationId: null,
      forkFromMessageId: null,
      title: 'Chat',
      sessionId: 'chat-10',
      lastMessageAt: '2026-01-01T00:00:00Z',
      messageCount: 1,
    };
    convStore.messages = [
      {
        id: 1,
        conversationId: 10,
        turnId: 1,
        role: 'user',
        blocks: [{ type: 'text', text: 'hello' }],
        createdAt: '2026-01-01T00:00:00Z',
      },
    ];
    await wrapper.vm.$nextTick();
    expect(wrapper.find('[data-testid="fork-to-webapp-btn"]').exists()).toBe(false);

    convStore.activeConversation = {
      ...convStore.activeConversation,
      mode: 'task',
    };
    await wrapper.vm.$nextTick();
    expect(wrapper.find('[data-testid="locked-mode-badge"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="fork-to-chat-btn"]').exists()).toBe(false);
  });

  it('WorkspaceView defaults sidebar closed on mobile viewports and stacks drawer above canvas header', async () => {
    const prevWidth = window.innerWidth;
    Object.defineProperty(window, 'innerWidth', { configurable: true, writable: true, value: 390 });
    try {
      const authStore = useAuthStore();
      authStore.user = makeTestUser({ id: 7, nickname: 'alice' });
      authStore.hydrated = true;

      const convStore = useConversationStore();
      vi.spyOn(convStore, 'loadConversations').mockResolvedValue([]);

      const siteStore = useSiteStore();
      siteStore.site = {
        id: 15,
        userId: 7,
        title: 'Demo Site',
        currentVersion: 1,
        previewVersion: 2,
        status: 'READY',
      };
      siteStore.activePreviewVersion = 2;
      siteStore.activePreviewUrl = '/sites-preview/7/15/v2/';
      siteStore.isCanvasOpen = true;

      const router = createAppRouter(createMemoryHistory());
      await router.push('/');
      await router.isReady();

      const wrapper = mount(WorkspaceView, {
        global: { plugins: [router] },
      });

      // Mobile starts with sidebar drawer collapsed
      expect(wrapper.find('aside').exists()).toBe(false);

      // Open drawer on mobile and ensure sidebar (z-50) layers strictly above WebAppCanvas header (z-20)
      await wrapper.find('button[aria-label="展开侧边栏"]').trigger('click');
      const sidebarEl = wrapper.find('aside');
      const canvasHeader = wrapper.find('[data-testid="webapp-canvas"] header');
      expect(sidebarEl.exists()).toBe(true);
      expect(sidebarEl.classes()).toContain('z-50');
      expect(canvasHeader.classes()).toContain('z-20');
    } finally {
      Object.defineProperty(window, 'innerWidth', { configurable: true, writable: true, value: prevWidth });
    }
  });
});
