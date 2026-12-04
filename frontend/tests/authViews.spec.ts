import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import { createMemoryHistory } from 'vue-router';
import * as authApi from '@/api/auth';
import { ApiError } from '@/api/client';
import { createAppRouter } from '@/router';
import { resetAuthHydrationCache, useAuthStore } from '@/stores/auth';
import * as authUtils from '@/utils/auth';
import ForgotPasswordView from '@/views/ForgotPasswordView.vue';
import LoginView from '@/views/LoginView.vue';
import OAuthCallbackView from '@/views/OAuthCallbackView.vue';
import RegisterView from '@/views/RegisterView.vue';
import { makeTestUser } from './helpers/user';

describe('Auth Views: LoginView, RegisterView, ForgotPasswordView, OAuthCallbackView', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    resetAuthHydrationCache();
  });

  afterEach(() => {
    vi.restoreAllMocks();
    resetAuthHydrationCache();
  });

  it('LoginView validates empty fields, submits password login, shows reset banner, and triggers GitHub OAuth redirect', async () => {
    const authStore = useAuthStore();
    authStore.hydrated = true;
    const loginSpy = vi
      .spyOn(authStore, 'login')
      .mockResolvedValue(makeTestUser({ id: 7, nickname: 'Alice' }));
    const oauthUrlSpy = vi
      .spyOn(authApi, 'fetchOAuthAuthorizeUrl')
      .mockResolvedValue({ authorizeUrl: 'https://github.com/login/oauth/authorize?state=s1', state: 's1' });
    const redirectSpy = vi.spyOn(authUtils, 'redirectToExternalUrl').mockImplementation(() => {});

    const router = createAppRouter(createMemoryHistory());
    await router.push('/login?redirect=/c/12&reset=1');
    await router.isReady();

    const wrapper = mount(LoginView, {
      global: { plugins: [router] },
    });

    // Epsilon brand copy with zero internal tech-stack jargon
    expect(wrapper.text()).toContain('登录 Epsilon');
    expect(wrapper.text()).toContain('深度对话与分支探索');
    expect(wrapper.text()).toContain('实时网页应用创作');
    expect(wrapper.text()).toContain('大纲驱动 PPT 创作');
    expect(wrapper.text()).not.toContain('AgentScope');
    expect(wrapper.text()).not.toContain('Docker');
    expect(wrapper.text()).not.toContain('HttpOnly');
    expect(wrapper.find('[data-testid="login-reset-banner"]').text()).toContain('密码已重置');
    expect(wrapper.find('[data-testid="forgot-password-link"]').attributes('href')).toBe('/forgot-password');

    await wrapper.find('form').trigger('submit');
    expect(wrapper.find('[role="alert"]').text()).toContain('请输入邮箱和密码');

    await wrapper.find('#login-account').setValue('alice@example.com');
    await wrapper.find('#login-password').setValue('secret123');
    await wrapper.find('form').trigger('submit');
    await flushPromises();

    expect(loginSpy).toHaveBeenCalledWith({
      account: 'alice@example.com',
      password: 'secret123',
    });

    // GitHub OAuth login button
    await wrapper.find('[data-testid="github-login-btn"]').trigger('click');
    await flushPromises();
    expect(oauthUrlSpy).toHaveBeenCalledWith('github', '/c/12');
    expect(redirectSpy).toHaveBeenCalledWith('https://github.com/login/oauth/authorize?state=s1');
    wrapper.unmount();

    // QQ OAuth login button
    oauthUrlSpy.mockResolvedValueOnce({
      authorizeUrl: 'https://graph.qq.com/oauth2.0/authorize?state=s_qq',
      state: 's_qq',
    });
    await router.push('/login?redirect=/c/12');
    await router.isReady();
    const qqWrapper = mount(LoginView, {
      global: { plugins: [router] },
    });
    await qqWrapper.find('[data-testid="qq-login-btn"]').trigger('click');
    await flushPromises();
    expect(oauthUrlSpy).toHaveBeenCalledWith('qq', '/c/12');
    expect(redirectSpy).toHaveBeenCalledWith('https://graph.qq.com/oauth2.0/authorize?state=s_qq');
    qqWrapper.unmount();
  });

  it('LoginView supports email-code login tab with countdown and displays 404 unregistered error', async () => {
    const authStore = useAuthStore();
    authStore.hydrated = true;

    const sendCodeSpy = vi
      .spyOn(authApi, 'sendEmailCode')
      .mockResolvedValue({ cooldownSeconds: 60, expireSeconds: 300 });
    const emailCodeLoginSpy = vi
      .spyOn(authStore, 'loginWithEmailCode')
      .mockImplementationOnce(async () => {
        authStore.error = '该邮箱尚未注册';
        throw new ApiError(404, '该邮箱尚未注册');
      })
      .mockResolvedValueOnce(makeTestUser({ id: 8, email: 'alice@example.com', nickname: 'Alice' }));

    const router = createAppRouter(createMemoryHistory());
    await router.push('/login');
    await router.isReady();

    const wrapper = mount(LoginView, {
      global: { plugins: [router] },
    });

    await wrapper.find('[data-testid="login-tab-email-code"]').trigger('click');
    await wrapper.find('#login-email').setValue('alice@example.com');
    await wrapper.find('[data-testid="login-send-code-btn"]').trigger('click');
    await flushPromises();

    expect(sendCodeSpy).toHaveBeenCalledWith({
      email: 'alice@example.com',
      purpose: 'LOGIN',
    });
    expect(wrapper.find('[data-testid="login-send-code-btn"]').text()).toContain('60s 后重发');

    await wrapper.find('#login-code').setValue('123456');
    await wrapper.find('form').trigger('submit');
    await flushPromises();
    expect(wrapper.find('[role="alert"]').text()).toContain('该邮箱尚未注册');

    await wrapper.find('form').trigger('submit');
    await flushPromises();
    expect(emailCodeLoginSpy).toHaveBeenCalledWith({
      email: 'alice@example.com',
      code: '123456',
    });
  });

  it('RegisterView sends REGISTER code, validates password mismatch, submits with optional nickname, and redirects', async () => {
    const authStore = useAuthStore();
    authStore.hydrated = true;
    const sendCodeSpy = vi
      .spyOn(authApi, 'sendEmailCode')
      .mockResolvedValue({ cooldownSeconds: 60, expireSeconds: 300 });
    const registerSpy = vi.spyOn(authStore, 'register').mockResolvedValue({
      autoLoggedIn: false,
      user: makeTestUser({ id: 9, email: 'bob@example.com', nickname: 'Bob' }),
    });

    const router = createAppRouter(createMemoryHistory());
    await router.push('/register');
    await router.isReady();

    const wrapper = mount(RegisterView, {
      global: { plugins: [router] },
    });

    await wrapper.find('#register-email').setValue('bob@example.com');
    await wrapper.find('[data-testid="register-send-code-btn"]').trigger('click');
    await flushPromises();
    expect(sendCodeSpy).toHaveBeenCalledWith({
      email: 'bob@example.com',
      purpose: 'REGISTER',
    });

    await wrapper.find('#register-code').setValue('654321');
    await wrapper.find('#register-nickname').setValue('Bob');
    await wrapper.find('#register-password').setValue('secret123');
    await wrapper.find('#register-confirm').setValue('different');
    await wrapper.find('form').trigger('submit');
    expect(wrapper.find('[role="alert"]').text()).toContain('两次输入的密码不一致');

    await wrapper.find('#register-confirm').setValue('secret123');
    await wrapper.find('form').trigger('submit');
    await flushPromises();

    expect(registerSpy).toHaveBeenCalledWith({
      email: 'bob@example.com',
      code: '654321',
      password: 'secret123',
      nickname: 'Bob',
    });
    await vi.waitFor(() => {
      expect(router.currentRoute.value.name).toBe('login');
      expect(router.currentRoute.value.query.registered).toBe('1');
    });
  });

  it('ForgotPasswordView sends RESET_PASSWORD code, resets password, and redirects to /login?reset=1', async () => {
    const authStore = useAuthStore();
    authStore.hydrated = true;

    const sendCodeSpy = vi
      .spyOn(authApi, 'sendEmailCode')
      .mockResolvedValue({ cooldownSeconds: 60, expireSeconds: 300 });
    const resetSpy = vi.spyOn(authApi, 'resetPassword').mockResolvedValue();

    const router = createAppRouter(createMemoryHistory());
    await router.push('/forgot-password');
    await router.isReady();

    const wrapper = mount(ForgotPasswordView, {
      global: { plugins: [router] },
    });

    await wrapper.find('#forgot-email').setValue('alice@example.com');
    await wrapper.find('[data-testid="forgot-send-code-btn"]').trigger('click');
    await flushPromises();
    expect(sendCodeSpy).toHaveBeenCalledWith({
      email: 'alice@example.com',
      purpose: 'RESET_PASSWORD',
    });

    await wrapper.find('#forgot-code').setValue('888999');
    await wrapper.find('#forgot-password').setValue('newpass123');
    await wrapper.find('#forgot-confirm').setValue('newpass123');
    await wrapper.find('form').trigger('submit');
    await flushPromises();

    expect(resetSpy).toHaveBeenCalledWith({
      email: 'alice@example.com',
      code: '888999',
      newPassword: 'newpass123',
    });
    await vi.waitFor(() => {
      expect(router.currentRoute.value.name).toBe('login');
      expect(router.currentRoute.value.query.reset).toBe('1');
    });
  });

  it('OAuthCallbackView handles LOGIN mode, BIND mode, and error states cleanly', async () => {
    // 1. LOGIN mode
    const authStore = useAuthStore();
    authStore.hydrated = true;
    const githubUser = makeTestUser({
      id: 21,
      email: 'octo@example.com',
      nickname: 'Octocat',
      hasPassword: false,
      oauthBindings: [{ provider: 'GITHUB', providerUsername: 'octocat' }],
    });
    const callbackSpy = vi.spyOn(authApi, 'completeOAuthCallback').mockResolvedValueOnce({
      action: 'LOGIN',
      redirect: '/c/55',
      auth: { token: 'oauth-jwt', user: githubUser },
      user: githubUser,
    });

    const router = createAppRouter(createMemoryHistory());
    await router.push('/oauth/github/callback?code=gh_code&state=gh_state');
    await router.isReady();
    const replaceSpy = vi.spyOn(router, 'replace');

    const wrapper = mount(OAuthCallbackView, {
      global: { plugins: [router] },
    });
    await flushPromises();

    expect(callbackSpy).toHaveBeenCalledWith('github', { code: 'gh_code', state: 'gh_state' });
    expect(authStore.user).toEqual(githubUser);
    expect(authStore.token).toBe('oauth-jwt');
    expect(replaceSpy).toHaveBeenCalledWith('/c/55');
    wrapper.unmount();

    // 2. BIND mode (already authenticated)
    const boundUser = makeTestUser({
      id: 7,
      email: 'alice@example.com',
      nickname: 'Alice',
      oauthBindings: [{ provider: 'GITHUB', providerUsername: 'alice-gh' }],
    });
    authStore.user = makeTestUser({ id: 7, email: 'alice@example.com', nickname: 'Alice' });
    authStore.token = 'existing-jwt';
    callbackSpy.mockResolvedValueOnce({
      action: 'BIND',
      redirect: '/',
      auth: null,
      user: boundUser,
    });

    await router.push('/oauth/github/callback?code=bind_code&state=bind_state');
    await router.isReady();
    replaceSpy.mockClear();

    const bindWrapper = mount(OAuthCallbackView, {
      global: { plugins: [router] },
    });
    await flushPromises();

    expect(authStore.token).toBe('existing-jwt');
    expect(authStore.user?.oauthBindings).toHaveLength(1);
    expect(replaceSpy).toHaveBeenCalledWith({
      path: '/',
      query: { oauthBound: 'github' },
    });
    bindWrapper.unmount();

    // 3. Error state (provider error query or API error)
    authStore.clearSession();
    await router.push('/oauth/github/callback?error=access_denied');
    await router.isReady();

    const errWrapper = mount(OAuthCallbackView, {
      global: { plugins: [router] },
    });
    await flushPromises();

    expect(errWrapper.find('[data-testid="oauth-callback-error"]').text()).toContain('取消 GitHub 授权');
    expect(errWrapper.find('[data-testid="oauth-callback-back-link"]').attributes('href')).toBe('/login');
    errWrapper.unmount();

    // 4. QQ OAuth callback error label check
    await router.push('/oauth/qq/callback?error=access_denied');
    await router.isReady();
    const qqErrWrapper = mount(OAuthCallbackView, {
      global: { plugins: [router] },
    });
    await flushPromises();
    expect(qqErrWrapper.find('[data-testid="oauth-callback-error"]').text()).toContain('取消 QQ 授权');
    qqErrWrapper.unmount();
  });
});
