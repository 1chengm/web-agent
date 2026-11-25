import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import { createMemoryHistory } from 'vue-router';
import { createAppRouter } from '@/router';
import { resetAuthHydrationCache, useAuthStore } from '@/stores/auth';
import LoginView from '@/views/LoginView.vue';
import RegisterView from '@/views/RegisterView.vue';

describe('LoginView & RegisterView', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    resetAuthHydrationCache();
  });

  afterEach(() => {
    vi.restoreAllMocks();
    resetAuthHydrationCache();
  });

  it('LoginView validates empty fields, submits login, and navigates safely', async () => {
    const authStore = useAuthStore();
    authStore.hydrated = true;
    const loginSpy = vi
      .spyOn(authStore, 'login')
      .mockResolvedValue({ id: 7, username: 'alice' });

    const router = createAppRouter(createMemoryHistory());
    await router.push('/login?redirect=/c/12');
    await router.isReady();

    const wrapper = mount(LoginView, {
      global: { plugins: [router] },
    });

    await wrapper.find('form').trigger('submit');
    expect(wrapper.find('[role="alert"]').text()).toContain('请输入用户名和密码');

    await wrapper.find('#login-username').setValue('alice');
    await wrapper.find('#login-password').setValue('secret123');
    await wrapper.find('form').trigger('submit');

    expect(loginSpy).toHaveBeenCalledWith({
      username: 'alice',
      password: 'secret123',
    });
  });

  it('RegisterView validates password mismatch and redirects to /login?registered=1 when no token returned', async () => {
    const authStore = useAuthStore();
    authStore.hydrated = true;
    const registerSpy = vi
      .spyOn(authStore, 'register')
      .mockResolvedValue({ autoLoggedIn: false, user: { id: 9, username: 'bob' } });

    const router = createAppRouter(createMemoryHistory());
    await router.push('/register');
    await router.isReady();

    const wrapper = mount(RegisterView, {
      global: { plugins: [router] },
    });

    await wrapper.find('#register-username').setValue('bob');
    await wrapper.find('#register-password').setValue('secret123');
    await wrapper.find('#register-confirm').setValue('different');
    await wrapper.find('form').trigger('submit');
    expect(wrapper.find('[role="alert"]').text()).toContain('两次输入的密码不一致');

    await wrapper.find('#register-confirm').setValue('secret123');
    await wrapper.find('form').trigger('submit');
    expect(registerSpy).toHaveBeenCalledWith({
      username: 'bob',
      password: 'secret123',
    });
    await vi.waitFor(() => {
      expect(router.currentRoute.value.name).toBe('login');
      expect(router.currentRoute.value.query.registered).toBe('1');
    });
  });
});
