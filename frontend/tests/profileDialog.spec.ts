import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import ProfileDialog from '@/components/ProfileDialog.vue';
import Sidebar from '@/components/Sidebar.vue';
import { useAuthStore } from '@/stores/auth';
import * as authUtils from '@/utils/auth';
import { makeTestUser } from './helpers/user';

function jsonRes(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

describe('ProfileDialog (Nickname & Account Security Tab) & Sidebar User Display', () => {
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    setActivePinia(createPinia());
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('Sidebar displays nickname and email subtitle, falling back cleanly when nickname is blank', () => {
    const authStore = useAuthStore();
    authStore.user = makeTestUser({
      id: 7,
      nickname: 'Ada Lovelace',
      email: 'ada@example.com',
    });

    const wrapper = mount(Sidebar);
    expect(wrapper.find('[data-testid="profile-entry-btn"]').text()).toContain('Ada Lovelace');
    expect(wrapper.find('[data-testid="sidebar-user-email"]').text()).toBe('ada@example.com');
    wrapper.unmount();

    authStore.user = makeTestUser({
      id: 8,
      nickname: '',
      email: 'fallback@example.com',
    });
    const fallbackWrapper = mount(Sidebar);
    expect(fallbackWrapper.find('[data-testid="profile-entry-btn"]').text()).toContain(
      'fallback@example.com',
    );
    fallbackWrapper.unmount();
  });

  it('ProfileDialog edits nickname and handles security tab email bind, set/change password, and GitHub bind/unbind', async () => {
    const authStore = useAuthStore();
    // Start as a GitHub-only user (no password yet, no email yet, GitHub bound)
    authStore.user = makeTestUser({
      id: 15,
      email: null,
      emailVerified: false,
      nickname: 'OctoDev',
      hasPassword: false,
      oauthBindings: [
        {
          provider: 'GITHUB',
          providerUsername: 'octodev',
          providerNickname: 'Octo Dev',
          providerAvatar: 'https://avatars.githubusercontent.com/u/1?v=4',
        },
      ],
    });

    const redirectSpy = vi.spyOn(authUtils, 'redirectToExternalUrl').mockImplementation(() => {});

    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.endsWith('/api/users/profile/update')) {
        const body = JSON.parse(String(init?.body ?? '{}')) as { nickname?: string };
        return Promise.resolve(
          jsonRes(200, {
            code: 0,
            data: {
              ...authStore.user,
              nickname: body.nickname ?? authStore.user?.nickname,
            },
          }),
        );
      }
      if (url.endsWith('/api/users/email/bind-code')) {
        return Promise.resolve(
          jsonRes(200, {
            code: 0,
            data: { cooldownSeconds: 60, expireSeconds: 300 },
          }),
        );
      }
      if (url.endsWith('/api/users/email/bind')) {
        const body = JSON.parse(String(init?.body ?? '{}')) as { email: string };
        return Promise.resolve(
          jsonRes(200, {
            code: 0,
            data: {
              ...authStore.user,
              email: body.email,
              emailVerified: true,
            },
          }),
        );
      }
      if (url.endsWith('/api/users/password/update')) {
        const body = JSON.parse(String(init?.body ?? '{}')) as { oldPassword?: string };
        return Promise.resolve(
          jsonRes(200, {
            code: 0,
            data: {
              ...authStore.user,
              hasPassword: true,
              // echo marker check only in test via fetchMock calls
              nickname: body.oldPassword ? authStore.user?.nickname : authStore.user?.nickname,
            },
          }),
        );
      }
      if (url.endsWith('/api/users/oauth/github/unbind')) {
        if (!authStore.user?.emailVerified) {
          return Promise.resolve(
            jsonRes(400, {
              success: false,
              code: 400,
              message: '无法解绑：请先绑定并验证邮箱后再解绑唯一登录方式',
            }),
          );
        }
        return Promise.resolve(
          jsonRes(200, {
            code: 0,
            data: {
              ...authStore.user,
              oauthBindings: [],
            },
          }),
        );
      }
      if (url.endsWith('/api/users/oauth/github/bind-url')) {
        return Promise.resolve(
          jsonRes(200, {
            code: 0,
            data: {
              authorizeUrl: 'https://github.com/login/oauth/authorize?state=bind123',
              state: 'bind123',
            },
          }),
        );
      }
      if (url.endsWith('/api/users/oauth/qq/bind-url')) {
        return Promise.resolve(
          jsonRes(200, {
            code: 0,
            data: {
              authorizeUrl: 'https://graph.qq.com/oauth2.0/authorize?state=bind_qq',
              state: 'bind_qq',
            },
          }),
        );
      }
      return Promise.resolve(jsonRes(200, {}));
    });

    const wrapper = mount(ProfileDialog, {
      props: { open: true },
      global: { stubs: { Teleport: true } },
    });

    // 1. Edit nickname on Basic tab
    const nicknameInput = wrapper.find('[data-testid="profile-nickname-input"]');
    expect((nicknameInput.element as HTMLInputElement).value).toBe('OctoDev');
    await nicknameInput.setValue('OctoMaster');
    await wrapper.find('[data-testid="profile-save-btn"]').trigger('click');
    await flushPromises();
    expect(authStore.user?.nickname).toBe('OctoMaster');
    expect(wrapper.text()).toContain('昵称已更新');

    // 2. Switch to Account Security tab
    await wrapper.find('[data-testid="profile-tab-security"]').trigger('click');
    await flushPromises();

    // 2a. GitHub unbind blocked by backend anti-lockout before email is bound
    expect(wrapper.find('[data-testid="security-oauth-section"]').text()).toContain('@octodev');
    await wrapper.find('[data-testid="security-github-unbind-btn"]').trigger('click');
    await wrapper.find('[data-testid="security-github-unbind-confirm-btn"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="security-oauth-error"]').text()).toContain('无法解绑');

    // 2b. Set initial password (oldPassword input hidden when hasPassword === false)
    expect(wrapper.find('[data-testid="security-old-password-input"]').exists()).toBe(false);
    await wrapper.find('[data-testid="security-new-password-input"]').setValue('initpass123');
    await wrapper.find('[data-testid="security-confirm-password-input"]').setValue('initpass123');
    await wrapper.find('[data-testid="security-password-submit-btn"]').trigger('click');
    await flushPromises();
    expect(authStore.user?.hasPassword).toBe(true);
    expect(wrapper.text()).toContain('初始密码已设置');

    // Now oldPassword input appears for password change
    expect(wrapper.find('[data-testid="security-old-password-input"]').exists()).toBe(true);
    await wrapper.find('[data-testid="security-old-password-input"]').setValue('initpass123');
    await wrapper.find('[data-testid="security-new-password-input"]').setValue('changedpass456');
    await wrapper.find('[data-testid="security-confirm-password-input"]').setValue('changedpass456');
    await wrapper.find('[data-testid="security-password-submit-btn"]').trigger('click');
    await flushPromises();
    expect(wrapper.text()).toContain('密码已更新');

    // 2c. Bind email with verification code
    await wrapper.find('[data-testid="security-email-input"]').setValue('octo@example.com');
    await wrapper.find('[data-testid="security-send-email-code-btn"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="security-send-email-code-btn"]').text()).toContain('60s 后重发');

    await wrapper.find('[data-testid="security-email-code-input"]').setValue('112233');
    await wrapper.find('[data-testid="security-bind-email-btn"]').trigger('click');
    await flushPromises();
    expect(authStore.user?.email).toBe('octo@example.com');
    expect(authStore.user?.emailVerified).toBe(true);
    expect(wrapper.find('[data-testid="security-email-status"]').text()).toContain('已验证');

    // 2d. Now unbind GitHub succeeds and switches to Bind GitHub button
    await wrapper.find('[data-testid="security-github-unbind-btn"]').trigger('click');
    await wrapper.find('[data-testid="security-github-unbind-confirm-btn"]').trigger('click');
    await flushPromises();
    expect(authStore.user?.oauthBindings).toEqual([]);
    expect(wrapper.find('[data-testid="security-oauth-success"]').text()).toContain('已解绑 GitHub 账号');

    // 2e. Clicking Bind QQ requests qq bind-url and redirects
    await wrapper.find('[data-testid="security-qq-bind-btn"]').trigger('click');
    await flushPromises();
    expect(redirectSpy).toHaveBeenCalledWith(
      'https://graph.qq.com/oauth2.0/authorize?state=bind_qq',
    );

    // Re-open security state for GitHub bind test
    await wrapper.setProps({ open: false });
    await wrapper.setProps({ open: true, initialTab: 'security' });
    await flushPromises();

    // 2f. Clicking Bind GitHub requests bind-url and redirects
    await wrapper.find('[data-testid="security-github-bind-btn"]').trigger('click');
    await flushPromises();
    expect(redirectSpy).toHaveBeenCalledWith(
      'https://github.com/login/oauth/authorize?state=bind123',
    );
  });
});
