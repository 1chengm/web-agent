import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createPinia, setActivePinia } from 'pinia';
import { resetAuthHydrationCache, useAuthStore } from '@/stores/auth';
import { useConversationStore } from '@/stores/conversation';
import { useSiteStore } from '@/stores/site';
import { useTurnStore } from '@/stores/turn';

function jsonRes(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

describe('useAuthStore', () => {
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

  it('login() stores user and token and sets authenticated state', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonRes(200, { token: 'jwt-123', user: { id: 7, username: 'alice' } }),
    );

    const authStore = useAuthStore();
    const user = await authStore.login({ username: 'alice', password: 'secret' });

    expect(user).toEqual({ id: 7, username: 'alice', avatarUrl: null });
    expect(authStore.token).toBe('jwt-123');
    expect(authStore.isAuthenticated).toBe(true);
    expect(authStore.hydrated).toBe(true);
  });

  it('register() supports 201 without token and surfaces 409 duplicate username', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonRes(201, { user: { id: 9, username: 'bob' } }),
    );

    const authStore = useAuthStore();
    const res = await authStore.register({ username: 'bob', password: 'password123' });
    expect(res).toEqual({
      autoLoggedIn: false,
      user: { id: 9, username: 'bob', avatarUrl: null },
    });
    expect(authStore.isAuthenticated).toBe(false);

    fetchMock.mockResolvedValueOnce(
      jsonRes(409, { message: '用户名已存在' }),
    );
    await expect(
      authStore.register({ username: 'bob', password: 'password123' }),
    ).rejects.toThrow('用户名已存在');
    expect(authStore.error).toBe('用户名已存在');
  });

  it('hydrateSession() deduplicates concurrent /api/users/profile calls and clears on 401', async () => {
    fetchMock.mockResolvedValueOnce(jsonRes(200, { id: 5, username: 'carol' }));

    const authStore = useAuthStore();
    const [u1, u2] = await Promise.all([
      authStore.hydrateSession(),
      authStore.hydrateSession(),
    ]);

    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(u1).toEqual({ id: 5, username: 'carol', avatarUrl: null });
    expect(u2).toEqual({ id: 5, username: 'carol', avatarUrl: null });
    expect(authStore.hydrated).toBe(true);

    // Force re-hydrate on 401
    fetchMock.mockResolvedValueOnce(jsonRes(401, { message: 'Unauthorized' }));
    const u3 = await authStore.hydrateSession(true);
    expect(u3).toBeNull();
    expect(authStore.isAuthenticated).toBe(false);
    expect(authStore.token).toBeNull();
  });

  it('logout() calls /api/users/logout and resets dependent conversation/turn/site stores', async () => {
    const authStore = useAuthStore();
    const convStore = useConversationStore();
    const turnStore = useTurnStore();
    const siteStore = useSiteStore();

    authStore.user = { id: 1, username: 'alice' };
    authStore.token = 'jwt';
    convStore.conversations = [
      {
        id: 10,
        mode: 'web_app',
        parentConversationId: null,
        forkFromMessageId: null,
        title: 'Coffee App',
        sessionId: 'chat-10',
        lastMessageAt: '2026-01-01T00:00:00Z',
        messageCount: 2,
      },
    ];
    convStore.activeConversationId = 10;
    turnStore.activeTurnId = 99;
    siteStore.isCanvasOpen = true;

    fetchMock.mockResolvedValueOnce(new Response(null, { status: 200 }));
    await authStore.logout();

    expect(authStore.user).toBeNull();
    expect(authStore.token).toBeNull();
    expect(convStore.conversations).toEqual([]);
    expect(convStore.activeConversationId).toBeNull();
    expect(turnStore.activeTurnId).toBeNull();
    expect(siteStore.isCanvasOpen).toBe(false);
  });
});
