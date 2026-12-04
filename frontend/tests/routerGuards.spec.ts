import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createPinia, setActivePinia } from 'pinia';
import { createMemoryHistory } from 'vue-router';
import { createAppRouter } from '@/router';
import { resetAuthHydrationCache, useAuthStore } from '@/stores/auth';
import { makeTestUser } from './helpers/user';

describe('Router Auth Guards', () => {
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    setActivePinia(createPinia());
    resetAuthHydrationCache();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    resetAuthHydrationCache();
  });

  it('hydrates session when navigating to protected route and redirects unauthenticated user to /login', async () => {
    fetchMock.mockResolvedValueOnce(
      new Response(JSON.stringify({ message: 'Unauthorized' }), {
        status: 401,
        headers: { 'Content-Type': 'application/json' },
      }),
    );

    const router = createAppRouter(createMemoryHistory());
    await router.push('/c/12');
    await router.isReady();

    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(router.currentRoute.value.name).toBe('login');
    expect(router.currentRoute.value.query.redirect).toBe('/c/12');
  });

  it('redirects authenticated user away from guestOnly routes (/login, /register, /forgot-password) to /', async () => {
    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 7, nickname: 'alice' });
    authStore.hydrated = true;

    const router = createAppRouter(createMemoryHistory());
    await router.push('/login');
    await router.isReady();
    expect(router.currentRoute.value.name).toBe('workspace');

    await router.push('/register');
    expect(router.currentRoute.value.name).toBe('workspace');

    await router.push('/forgot-password');
    expect(router.currentRoute.value.name).toBe('workspace');
  });

  it('allows /oauth/:provider/callback in BOTH unauthenticated (LOGIN) and authenticated (BIND) states', async () => {
    // Guest state
    const authStore = useAuthStore();
    authStore.user = null;
    authStore.hydrated = true;

    const router = createAppRouter(createMemoryHistory());
    await router.push('/oauth/github/callback?code=c1&state=s1');
    await router.isReady();
    expect(router.currentRoute.value.name).toBe('oauth-callback');
    expect(router.currentRoute.value.params.provider).toBe('github');

    // Authenticated state
    authStore.user = makeTestUser({ id: 7, nickname: 'alice' });
    await router.push('/oauth/github/callback?code=c2&state=s2');
    expect(router.currentRoute.value.name).toBe('oauth-callback');
    expect(router.currentRoute.value.query.code).toBe('c2');
  });

  it('allows authenticated user to access / and /c/:conversationId', async () => {
    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 7, nickname: 'alice' });
    authStore.hydrated = true;

    const router = createAppRouter(createMemoryHistory());
    await router.push('/c/42');
    await router.isReady();

    expect(router.currentRoute.value.name).toBe('conversation');
    expect(router.currentRoute.value.params.conversationId).toBe('42');
  });
});
