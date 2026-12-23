import { beforeEach, describe, expect, it, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import Composer from '@/components/Composer.vue';
import { useConversationStore } from '@/stores/conversation';
import { useTurnStore } from '@/stores/turn';
import * as skillApi from '@/api/skill';
import * as providerApi from '@/api/provider';
import * as quotaApi from '@/api/quota';
import * as userApi from '@/api/user';

vi.mock('vue-router', () => ({
  useRouter: () => ({ replace: vi.fn(), push: vi.fn() }),
}));

vi.mock('@/api/skill', () => ({
  listAvailableSkills: vi.fn(),
}));

vi.mock('@/api/provider', () => ({
  fetchAvailableModels: vi.fn(),
}));

vi.mock('@/api/quota', () => ({
  fetchMyQuota: vi.fn(),
}));

vi.mock('@/api/user', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/user')>();
  return {
    ...actual,
    updateModelPreference: vi.fn(),
  };
});

describe('Composer skills popover (no native title sprawl) and DSH model selector', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.clearAllMocks();
    vi.mocked(skillApi.listAvailableSkills).mockResolvedValue([
      { name: 'agent-browser', description: 'Browser automation CLI for AI agents', enabled: true },
      { name: 'pdf', description: 'Read and generate PDF documents', enabled: true },
    ]);
    vi.mocked(providerApi.fetchAvailableModels).mockResolvedValue({
      defaultModelRef: 'platform',
      platformDefault: {
        modelRef: 'platform',
        modelId: 'qwen4-max',
        label: 'Qwen4 Max',
        protocol: 'OPENAI_COMPAT',
        platformManaged: true,
        supportsThinking: true,
      },
      customGroups: [
        {
          providerId: 3,
          providerCode: 'magpie',
          displayName: 'Magpie',
          protocol: 'ANTHROPIC',
          models: [
            {
              modelRef: 'provider:3:claude-sonnet-4-5',
              modelId: 'claude-sonnet-4-5',
              label: 'Claude Sonnet 4.5',
              protocol: 'ANTHROPIC',
              platformManaged: false,
              supportsThinking: true,
            },
          ],
        },
      ],
    });
    vi.mocked(quotaApi.fetchMyQuota).mockResolvedValue({
      userId: 1,
      resourceCode: 'LLM_TOKEN',
      quotaTier: 1,
      quotaTierLabel: '普通用户',
      unlimited: false,
      totalAmount: 5_000_000,
      frozenAmount: 0,
      usedAmount: 180_000,
      availableAmount: 4_820_000,
      cacheReadDiscount: 0.2,
    });
    vi.mocked(userApi.updateModelPreference).mockResolvedValue({
      id: 1,
      email: 'alice@example.com',
      emailVerified: true,
      nickname: 'Alice',
      defaultModelRef: 'provider:3:claude-sonnet-4-5',
      hasPassword: true,
      roles: ['USER'],
      oauthBindings: [],
    });
  });

  it('replaces native title tooltip on skills pill with compact popover and switches model with persistence', async () => {
    const convStore = useConversationStore();
    convStore.selectedDraftMode = 'task';

    const wrapper = mount(Composer);
    await flushPromises();

    // Skills pill MUST NOT have giant native title attribute and matches sibling button height/font
    const skillsPill = wrapper.find('[data-testid="available-skills-pill"]');
    expect(skillsPill.exists()).toBe(true);
    expect(skillsPill.attributes('title')).toBeUndefined();
    expect(skillsPill.classes()).toContain('min-h-7.5');
    expect(skillsPill.classes()).toContain('text-xs');

    // Hovering opens compact popover listing skills with full descriptions
    await skillsPill.trigger('mouseenter');
    const skillsPop = wrapper.find('[data-testid="available-skills-popover"]');
    expect(skillsPop.exists()).toBe(true);
    expect(skillsPill.attributes('aria-expanded')).toBe('true');
    expect(skillsPop.text()).toContain('agent-browser');
    expect(skillsPop.text()).toContain('Browser automation CLI for AI agents');
    expect(skillsPop.text()).toContain('pdf');
    expect(skillsPop.text()).toContain('Read and generate PDF documents');

    // Model selector positioned in composer switches model and persists preference
    const modelTrigger = wrapper.find('[data-testid="model-selector-trigger"]');
    expect(modelTrigger.exists()).toBe(true);
    expect(modelTrigger.text()).toContain('Qwen4 Max');

    await modelTrigger.trigger('click');
    await wrapper.find('[data-testid="model-option-claude-sonnet-4-5"]').trigger('click');
    await flushPromises();

    expect(userApi.updateModelPreference).toHaveBeenCalledWith('provider:3:claude-sonnet-4-5');
    expect(modelTrigger.text()).toContain('Magpie · Claude Sonnet 4.5');

    // 402 Quota error banner emits open-settings('models')
    const turnStore = useTurnStore();
    turnStore.errorMessage = '平台免费 Token 配额已用尽';
    turnStore.errorStatus = 402;
    await flushPromises();

    await wrapper.find('[data-testid="quota-exhausted-configure-btn"]').trigger('click');
    expect(wrapper.emitted('open-settings')).toEqual([['models']]);

    wrapper.unmount();
  });

  it('opens Antigravity-style slash skill autocomplete on "/" and inserts skill with Task mode auto-activation', async () => {
    const convStore = useConversationStore();
    convStore.selectedDraftMode = 'chat';

    const wrapper = mount(Composer);
    await flushPromises();

    const textarea = wrapper.find('[data-testid="composer-input"]');
    await textarea.setValue('/');
    await flushPromises();

    const menu = wrapper.find('[data-testid="slash-skill-menu"]');
    expect(menu.exists()).toBe(true);
    expect(menu.text()).toContain('agent-browser');
    expect(menu.text()).toContain('pdf');

    // Typing "/pd" filters to pdf
    await textarea.setValue('/pd');
    await flushPromises();
    expect(wrapper.find('[data-testid="slash-skill-option-agent-browser"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="slash-skill-option-pdf"]').exists()).toBe(true);

    // Pressing Enter inserts "/pdf " and auto-activates Task draft mode without submitting
    await textarea.trigger('keydown', { key: 'Enter' });
    await flushPromises();
    expect((textarea.element as HTMLTextAreaElement).value).toBe('/pdf ');
    expect(convStore.selectedDraftMode).toBe('task');
    expect(wrapper.find('[data-testid="slash-skill-menu"]').exists()).toBe(false);

    wrapper.unmount();
  });
});
