import { beforeEach, describe, expect, it, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import ProfileDialog from '@/components/ProfileDialog.vue';
import { useAuthStore } from '@/stores/auth';
import * as quotaApi from '@/api/quota';
import * as providerApi from '@/api/provider';
import * as skillApi from '@/api/skill';
import * as userApi from '@/api/user';

vi.mock('@/api/quota', () => ({
  fetchMyQuota: vi.fn(),
  fetchMyQuotaLedger: vi.fn(),
  changeUserQuotaTier: vi.fn(),
  grantUserQuota: vi.fn(),
  fetchUserQuotaLedger: vi.fn(),
}));

vi.mock('@/api/provider', () => ({
  listModelProviders: vi.fn(),
  saveModelProvider: vi.fn(),
  deleteModelProvider: vi.fn(),
  testModelProvider: vi.fn(),
  fetchAvailableModels: vi.fn(),
}));

vi.mock('@/api/skill', () => ({
  listSkills: vi.fn(),
  getSkillDetail: vi.fn(),
  saveSkill: vi.fn(),
  toggleSkill: vi.fn(),
  deleteSkill: vi.fn(),
  importSkillsFromGit: vi.fn(),
  listAvailableSkills: vi.fn(),
}));

vi.mock('@/api/user', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/user')>();
  return {
    ...actual,
    listUsers: vi.fn(),
    updateUserStatus: vi.fn(),
  };
});

describe('ProfileDialog unified fixed-size settings modal & role gating', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.clearAllMocks();
    vi.mocked(quotaApi.fetchMyQuota).mockResolvedValue({
      userId: 1,
      resourceCode: 'LLM_TOKEN',
      quotaTier: 1,
      quotaTierLabel: '普通用户',
      unlimited: false,
      totalAmount: 5_000_000,
      frozenAmount: 50_000,
      usedAmount: 200_000,
      availableAmount: 4_750_000,
      cacheReadDiscount: 0.2,
    });
    vi.mocked(providerApi.listModelProviders).mockResolvedValue([]);
    vi.mocked(providerApi.fetchAvailableModels).mockResolvedValue({
      defaultModelRef: 'platform',
      platformDefault: {
        modelRef: 'platform',
        modelId: 'qwen4-max',
        label: 'qwen4-max',
        protocol: 'OPENAI_COMPAT',
        platformManaged: true,
        supportsThinking: true,
      },
      customGroups: [],
    });
    vi.mocked(skillApi.listSkills).mockResolvedValue([]);
    vi.mocked(userApi.listUsers).mockResolvedValue({
      items: [
        {
          id: 9,
          email: 'lingstar@example.com',
          nickname: 'Seven lingstar',
          avatarUrl: null,
          status: 1,
          roles: ['USER'],
          quotaTier: 1,
          quotaTierLabel: '普通用户',
          unlimited: false,
          totalAmount: 5_000_000,
          frozenAmount: 0,
          usedAmount: 0,
          availableAmount: 5_000_000,
          createdAt: '2026-12-20T00:00:00Z',
          lastLoginAt: '2026-12-23T01:00:00Z',
        },
      ],
      total: 1,
      page: 1,
      size: 15,
    });
  });

  it('hides skills and user management tabs for standard USER role and shows quota card', async () => {
    const authStore = useAuthStore();
    authStore.setUser({
      id: 2,
      email: 'user@example.com',
      emailVerified: true,
      nickname: '普通用户',
      hasPassword: true,
      roles: ['USER'],
      oauthBindings: [],
    });

    const wrapper = mount(ProfileDialog, {
      props: { open: true, initialTab: 'profile' },
      global: { stubs: { Teleport: true } },
    });
    await flushPromises();

    // Fixed dimensions shell
    expect(wrapper.find('[data-testid="settings-modal-shell"]').classes()).toContain('w-[min(95vw,56rem)]');
    expect(wrapper.find('[data-testid="profile-tab-models"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="profile-tab-skills"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="profile-tab-users"]').exists()).toBe(false);

    // Quota card rendered without "配置自有 API" shortcut button
    expect(wrapper.find('[data-testid="account-quota-card"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="quota-available-amount"]').text()).toContain('4.8M');
    expect(wrapper.find('[data-testid="quota-open-models-btn"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="quota-open-ledger-btn"]').exists()).toBe(true);

    // Clicking "模型供应商" tab switches to models panel
    await wrapper.find('[data-testid="profile-tab-models"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="model-provider-panel"]').exists()).toBe(true);

    wrapper.unmount();
  });

  it('shows embedded skill repository and user management tabs for ADMIN role', async () => {
    const authStore = useAuthStore();
    authStore.setUser({
      id: 1,
      email: 'admin@example.com',
      emailVerified: true,
      nickname: '管理员',
      hasPassword: true,
      roles: ['USER', 'ADMIN'],
      oauthBindings: [],
    });

    const wrapper = mount(ProfileDialog, {
      props: { open: true, initialTab: 'profile' },
      global: { stubs: { Teleport: true } },
    });
    await flushPromises();

    expect(wrapper.find('[data-testid="profile-tab-skills"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="profile-tab-users"]').exists()).toBe(true);

    await wrapper.find('[data-testid="profile-tab-skills"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="skill-manager-panel"]').exists()).toBe(true);

    await wrapper.find('[data-testid="profile-tab-users"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="user-management-panel"]').exists()).toBe(true);
    const userRowLayout = wrapper.find('[data-testid="user-mgmt-row-layout"]');
    expect(userRowLayout.exists()).toBe(true);
    expect(userRowLayout.classes()).toContain('flex-col');
    expect(userRowLayout.classes()).toContain('sm:flex-row');

    wrapper.unmount();
  });
});
