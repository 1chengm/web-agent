import { expect, test, createIsolatedUser } from '../helpers/authFixtures.ts';
import { ApiClient } from '../helpers/apiClient.ts';
import { env, uniqueUsername } from '../helpers/env.ts';

test.describe('@tier2 Area 1: Auth Negative & Security', () => {
  test('@tier2 auth-neg: duplicate username registration returns 409 Conflict', async ({
    userA,
  }) => {
    const anon = new ApiClient(env.baseUrl, env.backendUrl, 'none');
    const res = await anon.register(userA.username, 'AnotherPassword1!');
    expect(res.status).toBe(409);
    expect(res.setCookies.some((c) => c.toLowerCase().includes('access_token='))).toBe(false);
  });

  test('@tier2 auth-neg: login with wrong password returns 401 Unauthorized', async ({
    userA,
  }) => {
    const anon = new ApiClient(env.baseUrl, env.backendUrl, 'none');
    const res = await anon.login(userA.username, 'WrongPassword!999');
    expect(res.status).toBe(401);
    expect(res.setCookies.some((c) => c.toLowerCase().includes('access_token='))).toBe(false);
    expect((res.data as { token?: string } | null)?.token).toBeFalsy();
  });

  test('@tier2 auth-neg: login with non-existent username returns 401 Unauthorized', async () => {
    const anon = new ApiClient(env.baseUrl, env.backendUrl, 'none');
    const res = await anon.login(uniqueUsername('ghost'), 'Password123!');
    expect(res.status).toBe(401);
  });

  test('@tier2 auth-neg: tampered JWT signature in Bearer and Cookie returns 401', async () => {
    const user = await createIsolatedUser('tamper');
    const lastChar = user.token.slice(-1);
    const flipped = lastChar === 'A' ? 'B' : 'A';
    const tampered = `${user.token.slice(0, -1)}${flipped}`;

    const bearerRes = await user.api.me('none', {
      Authorization: `Bearer ${tampered}`,
    });
    expect(bearerRes.status).toBe(401);

    const cookieRes = await user.api.me('none', {
      Cookie: `access_token=${tampered}`,
    });
    expect(cookieRes.status).toBe(401);
  });

  test('@tier2 auth-neg: empty or missing credentials on register/login return 400', async () => {
    const anon = new ApiClient(env.baseUrl, env.backendUrl, 'none');

    const r1 = await anon.register('', '');
    expect(r1.status).toBe(400);

    const r2 = await anon.register('   ', '123');
    expect(r2.status).toBe(400);

    const r3 = await anon.request('POST', '/api/auth/login', {
      body: {},
      authMode: 'none',
    });
    expect(r3.status).toBe(400);
  });

  test('@tier2 auth-neg: unauthenticated access to protected APIs returns 401', async () => {
    const anon = new ApiClient(env.baseUrl, env.backendUrl, 'none');

    const checks = await Promise.all([
      anon.me('none'),
      anon.listConversations(),
      anon.listSites(),
      anon.submitTurn(1, 'unauthenticated'),
    ]);

    for (const res of checks) {
      expect(res.status).toBe(401);
    }
  });
});
