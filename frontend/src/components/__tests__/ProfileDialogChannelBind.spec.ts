import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import { createMemoryHistory } from 'vue-router';
import * as channelApi from '@/api/channel';
import { normalizeConversation } from '@/api/conversation';
import ProfileDialog from '@/components/ProfileDialog.vue';
import Sidebar from '@/components/Sidebar.vue';
import { createAppRouter } from '@/router';
import { useAuthStore } from '@/stores/auth';
import { useConversationStore } from '@/stores/conversation';
import { useTurnStore } from '@/stores/turn';
import { buildRenderSegments, normalizeMessageBlocks } from '@/utils/blocks';
import * as clipboardUtils from '@/utils/clipboard';
import WorkspaceView from '@/views/WorkspaceView.vue';

vi.mock('@/api/channel', () => ({
  generateChannelBindCode: vi.fn(),
  listChannelBindings: vi.fn(),
  unbindChannel: vi.fn(),
}));

describe('ProfileDialog IM channel bindings & IM sidebar/sync integration', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.clearAllMocks();
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('generates 8-char reverse bind code, copies command hint, displays channel scope labels and unbinds', async () => {
    const authStore = useAuthStore();
    authStore.setUser({
      id: 1,
      email: 'alice@example.com',
      emailVerified: true,
      nickname: 'Alice',
      hasPassword: true,
      roles: ['USER'],
      oauthBindings: [],
    });

    vi.mocked(channelApi.listChannelBindings).mockResolvedValue([
      {
        id: 10,
        channelType: 'feishu',
        identityScope: 'unified',
        externalNickname: 'Alice(飞书)',
        createdAt: '2026-12-05T16:00:00Z',
      },
      {
        id: 11,
        channelType: 'qq_bot',
        identityScope: 'dm',
        externalNickname: 'AliceQQ',
        createdAt: '2026-12-05T16:05:00Z',
      },
      {
        id: 12,
        channelType: 'qq_bot',
        identityScope: 'group_member',
        externalGroupId: 'grp_9',
        externalNickname: '产品Alice',
        createdAt: '2026-12-05T16:10:00Z',
      },
    ]);
    vi.mocked(channelApi.generateChannelBindCode).mockResolvedValue({
      code: 'A7K9P2M4',
      expiresInSeconds: 300,
      commandHint: '/bind A7K9P2M4',
    });
    vi.mocked(channelApi.unbindChannel).mockResolvedValue();
    const copySpy = vi.spyOn(clipboardUtils, 'copyTextToClipboard').mockResolvedValue(true);

    const wrapper = mount(ProfileDialog, {
      props: { open: true, initialTab: 'security' },
      global: { stubs: { Teleport: true } },
    });
    await flushPromises();

    expect(channelApi.listChannelBindings).toHaveBeenCalledTimes(1);
    const channelSection = wrapper.find('[data-testid="security-channel-section"]');
    expect(channelSection.exists()).toBe(true);
    expect(channelSection.text()).toContain('Alice(飞书)');
    expect(channelSection.text()).toContain('飞书');
    expect(channelSection.text()).toContain('QQ 私聊');
    expect(channelSection.text()).toContain('QQ 群聊');

    // 生成 8 位反向绑定码并一键复制
    await wrapper.find('[data-testid="generate-channel-bind-code-btn"]').trigger('click');
    await flushPromises();

    expect(channelApi.generateChannelBindCode).toHaveBeenCalledTimes(1);
    expect(wrapper.find('[data-testid="channel-bind-command-text"]').text()).toBe('/bind A7K9P2M4');
    expect(wrapper.find('[data-testid="channel-bind-code-countdown"]').text()).toContain('有效');

    await wrapper.find('[data-testid="copy-channel-bind-code-btn"]').trigger('click');
    await flushPromises();
    expect(copySpy).toHaveBeenCalledWith('/bind A7K9P2M4');

    // 点击解绑与二次确认后移除列表行
    await wrapper.find('[data-testid="channel-unbind-btn-11"]').trigger('click');
    await wrapper.find('[data-testid="channel-unbind-confirm-btn-11"]').trigger('click');
    await flushPromises();

    expect(channelApi.unbindChannel).toHaveBeenCalledWith(11);
    expect(wrapper.find('[data-testid="channel-binding-row-11"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="security-channel-success"]').text()).toContain('已解绑 QQ 私聊');

    wrapper.unmount();
  });

  it('normalizes conversation channel fields, renders sidebar badges, and safely handles sender metadata blocks', () => {
    const authStore = useAuthStore();
    authStore.setUser({
      id: 1,
      email: 'alice@example.com',
      emailVerified: true,
      nickname: 'Alice',
      hasPassword: true,
      roles: ['USER'],
      oauthBindings: [],
    });

    const convStore = useConversationStore();
    const feishuDm = normalizeConversation({
      id: 101,
      mode: 'ppt',
      title: '季度复盘 PPT',
      sessionId: 'chat-101',
      sourceChannel: 'feishu',
      sourceScope: 'dm',
      lastMessageAt: '2026-12-05T16:00:00Z',
      messageCount: 4,
    });
    const qqGroup = normalizeConversation({
      id: 102,
      mode: 'chat',
      title: '研发群问答',
      sessionId: 'chat-102',
      sourceChannel: 'qq_bot',
      sourceScope: 'group',
      lastMessageAt: '2026-12-05T16:01:00Z',
      messageCount: 6,
    });
    const webConv = normalizeConversation({
      id: 103,
      mode: 'chat',
      title: '普通网页对话',
      sessionId: 'chat-103',
      sourceChannel: 'web',
      sourceScope: 'dm',
      lastMessageAt: '2026-12-05T16:02:00Z',
      messageCount: 2,
    });
    convStore.conversations = [feishuDm, qqGroup, webConv];

    const wrapper = mount(Sidebar);
    expect(wrapper.find('[data-testid="conv-channel-badge-101"]').text()).toBe('飞书');
    expect(wrapper.find('[data-testid="conv-channel-badge-102"]').text()).toBe('QQ群');
    expect(wrapper.find('[data-testid="conv-channel-badge-103"]').exists()).toBe(false);
    wrapper.unmount();

    // 验证 sender 元数据块安全解析且不污染渲染段
    const blocks = normalizeMessageBlocks([
      { type: 'sender', label: '群友#a3f9', channel: 'qq_bot' },
      { type: 'text', source: 'main', text: '帮我总结纪要' },
    ]);
    expect(blocks).toHaveLength(2);
    expect(blocks[0]).toEqual({ type: 'sender', label: '群友#a3f9', channel: 'qq_bot' });
    const segments = buildRenderSegments(blocks);
    expect(segments).toHaveLength(1);
    expect(segments[0]).toMatchObject({ kind: 'text', text: '帮我总结纪要' });
  });

  it('WorkspaceView throttles visibilitychange sync to 15s and refreshes active IM conversation only when updated', async () => {
    vi.useFakeTimers();
    try {
      vi.setSystemTime(new Date('2026-12-05T16:00:00Z'));

      const authStore = useAuthStore();
      authStore.setUser({
        id: 1,
        email: 'alice@example.com',
        emailVerified: true,
        nickname: 'Alice',
        hasPassword: true,
        roles: ['USER'],
        oauthBindings: [],
      });

      const convStore = useConversationStore();
      const turnStore = useTurnStore();
      turnStore.turnStatus = 'IDLE';

      const initialImConv = {
        id: 201,
        mode: 'chat' as const,
        parentConversationId: null,
        forkFromMessageId: null,
        title: '飞书私聊',
        sessionId: 'chat-201',
        sourceChannel: 'feishu' as const,
        sourceScope: 'dm' as const,
        lastMessageAt: '2026-12-05T16:00:00Z',
        messageCount: 2,
      };
      const updatedImConv = {
        ...initialImConv,
        lastMessageAt: '2026-12-05T16:01:00Z',
        messageCount: 4,
      };

      const loadSpy = vi
        .spyOn(convStore, 'loadConversations')
        .mockResolvedValueOnce([initialImConv])
        .mockResolvedValueOnce([updatedImConv]);
      const selectSpy = vi.spyOn(convStore, 'selectConversation').mockResolvedValue();

      const router = createAppRouter(createMemoryHistory());
      await router.push('/');
      await router.isReady();

      const wrapper = mount(WorkspaceView, {
        global: { plugins: [router] },
      });
      await flushPromises();

      convStore.activeConversationId = 201;
      convStore.activeConversation = initialImConv;
      expect(loadSpy).toHaveBeenCalledTimes(1);

      // 15 秒冷却期内触发 visibilitychange：不重复拉取列表
      vi.advanceTimersByTime(5_000);
      document.dispatchEvent(new Event('visibilitychange'));
      await flushPromises();
      expect(loadSpy).toHaveBeenCalledTimes(1);
      expect(selectSpy).not.toHaveBeenCalled();

      // 超过 15 秒后切回前台：静默拉取列表并因 messageCount/lastMessageAt 变化刷新当前 IM 会话
      vi.advanceTimersByTime(11_000);
      document.dispatchEvent(new Event('visibilitychange'));
      await flushPromises();
      expect(loadSpy).toHaveBeenCalledTimes(2);
      expect(selectSpy).toHaveBeenCalledWith(201);

      wrapper.unmount();
    } finally {
      vi.useRealTimers();
    }
  });
});
