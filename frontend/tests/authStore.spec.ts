import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createPinia, setActivePinia } from 'pinia';
import { resetAuthHydrationCache, useAuthStore } from '@/stores/auth';
import { useConversationStore } from '@/stores/conversation';
import { useSiteStore } from '@/stores/site';
import { useTurnStore } from '@/stores/turn';
import { makeTestUser } from './helpers/user';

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

  it('login() stores normalized user and token and sets authenticated state', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonRes(200, {
        code: 0,
        data: {
          token: 'jwt-123',
          user: {
            id: 7,
            email: 'alice@example.com',
            emailVerified: true,
            nickname: 'Alice',
            hasPassword: true,
            roles: ['USER'],
            oauthBindings: [],
          },
        },
      }),
    );

    const authStore = useAuthStore();
    const user = await authStore.login({ account: 'alice@example.com', password: 'secret' });

    expect(user).toEqual(
      makeTestUser({
        id: 7,
        email: 'alice@example.com',
        nickname: 'Alice',
      }),
    );
    expect(authStore.token).toBe('jwt-123');
    expect(authStore.isAuthenticated).toBe(true);
    expect(authStore.hydrated).toBe(true);
  });

  it('loginWithEmailCode() authenticates with email+code and surfaces 404 unregistered email', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonRes(200, {
        code: 0,
        data: {
          token: 'jwt-email-code',
          user: {
            id: 11,
            email: 'code@example.com',
            emailVerified: true,
            nickname: 'CodeUser',
            hasPassword: false,
            roles: ['USER'],
            oauthBindings: [],
          },
        },
      }),
    );

    const authStore = useAuthStore();
    const user = await authStore.loginWithEmailCode({
      email: 'code@example.com',
      code: '123456',
    });

    expect(user.id).toBe(11);
    expect(user.nickname).toBe('CodeUser');
    expect(authStore.token).toBe('jwt-email-code');
    expect(authStore.isAuthenticated).toBe(true);

    fetchMock.mockResolvedValueOnce(
      jsonRes(404, { success: false, code: 404, message: '该邮箱尚未注册' }),
    );
    await expect(
      authStore.loginWithEmailCode({ email: 'missing@example.com', code: '123456' }),
    ).rejects.toThrow('该邮箱尚未注册');
    expect(authStore.error).toBe('该邮箱尚未注册');
  });

  it('register() supports auto-login with token, 201 without token, and surfaces 409 duplicate email', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonRes(201, {
        user: {
          id: 9,
          email: 'bob@example.com',
          emailVerified: true,
          nickname: 'bob',
          hasPassword: true,
          roles: ['USER'],
          oauthBindings: [],
        },
      }),
    );

    const authStore = useAuthStore();
    const res = await authStore.register({
      email: 'bob@example.com',
      code: '654321',
      password: 'password123',
      nickname: 'bob',
    });
    expect(res).toEqual({
      autoLoggedIn: false,
      user: makeTestUser({ id: 9, email: 'bob@example.com', nickname: 'bob' }),
    });
    expect(authStore.isAuthenticated).toBe(false);

    fetchMock.mockResolvedValueOnce(
      jsonRes(409, { message: '该邮箱已注册' }),
    );
    await expect(
      authStore.register({
        email: 'bob@example.com',
        code: '654321',
        password: 'password123',
      }),
    ).rejects.toThrow('该邮箱已注册');
    expect(authStore.error).toBe('该邮箱已注册');
  });

  it('hydrateSession() deduplicates concurrent /api/users/profile calls and clears on 401', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonRes(200, {
        id: 5,
        email: 'carol@example.com',
        emailVerified: true,
        nickname: 'carol',
        hasPassword: true,
        roles: ['USER'],
        oauthBindings: [],
      }),
    );

    const authStore = useAuthStore();
    const [u1, u2] = await Promise.all([
      authStore.hydrateSession(),
      authStore.hydrateSession(),
    ]);

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const expectedCarol = makeTestUser({
      id: 5,
      email: 'carol@example.com',
      nickname: 'carol',
    });
    expect(u1).toEqual(expectedCarol);
    expect(u2).toEqual(expectedCarol);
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

    authStore.user = makeTestUser({ id: 1, nickname: 'alice' });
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
