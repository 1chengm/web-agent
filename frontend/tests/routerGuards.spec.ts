import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createPinia, setActivePinia } from 'pinia';
import { createMemoryHistory } from 'vue-router';
import { createAppRouter } from '@/router';
import { resetAuthHydrationCache, useAuthStore } from '@/stores/auth';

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

  it('redirects authenticated user away from guestOnly routes (/login, /register) to /', async () => {
    const authStore = useAuthStore();
    authStore.user = { id: 7, username: 'alice' };
    authStore.hydrated = true;

    const router = createAppRouter(createMemoryHistory());
    await router.push('/login');
    await router.isReady();
    expect(router.currentRoute.value.name).toBe('workspace');

    await router.push('/register');
    expect(router.currentRoute.value.name).toBe('workspace');
  });

  it('allows authenticated user to access / and /c/:conversationId', async () => {
    const authStore = useAuthStore();
    authStore.user = { id: 7, username: 'alice' };
    authStore.hydrated = true;

    const router = createAppRouter(createMemoryHistory());
    await router.push('/c/42');
    await router.isReady();

    expect(router.currentRoute.value.name).toBe('conversation');
    expect(router.currentRoute.value.params.conversationId).toBe('42');
  });
});
