import { expect, test, createIsolatedUser } from '../helpers/authFixtures.ts';
import { ApiClient, parseSetCookieHeader } from '../helpers/apiClient.ts';
import { env, uniqueUsername } from '../helpers/env.ts';

test.describe('@tier1 Area 1: Auth (Register, Login, Bearer/Cookie, Logout)', () => {
  test('@tier1 auth: register creates user and returns sanitized profile', async () => {
    const api = new ApiClient(env.baseUrl, env.backendUrl);
    const username = uniqueUsername('reg');
    const password = env.defaultPassword;

    const res = await api.register(username, password);
    expect([200, 201]).toContain(res.status);
    expect(res.data?.user).toBeTruthy();
    expect(typeof res.data.user.id).toBe('number');
    expect(res.data.user.id).toBeGreaterThan(0);
    expect(res.data.user.username).toBe(username);

    expect(res.rawText).not.toMatch(/"password"\s*:/i);
    expect(res.rawText).not.toMatch(/"passwordHash"\s*:/i);
    expect(res.rawText).not.toMatch(/"password_hash"\s*:/i);
  });

  test('@tier1 auth: login returns Bearer JWT and HttpOnly SameSite=Lax Cookie', async () => {
    const api = new ApiClient(env.baseUrl, env.backendUrl);
    const username = uniqueUsername('login');
    const password = env.defaultPassword;

    const reg = await api.register(username, password);
    expect([200, 201]).toContain(reg.status);

    const loginRes = await api.login(username, password);
    expect(loginRes.status).toBe(200);
    expect(loginRes.data.token).toMatch(/^[^.]+\.[^.]+\.[^.]+$/);
    expect(loginRes.data.user.id).toBeGreaterThan(0);
    expect(loginRes.data.user.username).toBe(username);

    const accessCookieLine = loginRes.setCookies.find((line) =>
      line.trim().toLowerCase().startsWith('access_token='),
    );
    expect(accessCookieLine).toBeTruthy();
    const parsed = parseSetCookieHeader(accessCookieLine!);
    expect(parsed.value.length).toBeGreaterThan(10);
    expect(parsed.attributes.get('httponly')).toBe(true);
    expect(String(parsed.attributes.get('samesite') ?? '').toLowerCase()).toBe('lax');
    expect(parsed.attributes.get('path')).toBe('/');
    expect(parsed.attributes.get('max-age')).toBe('604800');
  });

  test('@tier1 auth: GET /api/auth/me authenticates via Authorization Bearer header', async () => {
    const user = await createIsolatedUser('bearer');
    const res = await user.api.me('bearer');
    expect(res.status).toBe(200);
    expect(res.data.id).toBe(user.id);
    expect(res.data.username).toBe(user.username);
  });

  test('@tier1 auth: GET /api/auth/me authenticates via access_token Cookie fallback', async () => {
    const user = await createIsolatedUser('cookie');
    const res = await user.api.me('cookie');
    expect(res.status).toBe(200);
    expect(res.data.id).toBe(user.id);
    expect(res.data.username).toBe(user.username);
  });

  test('@tier1 auth: Bearer header takes precedence over stale Cookie on /api/auth/me', async ({
    userA,
    userB,
  }) => {
    const res = await userB.api.me('none', {
      Authorization: `Bearer ${userB.token}`,
      Cookie: `access_token=${userA.token}`,
    });
    expect(res.status).toBe(200);
    expect(res.data.id).toBe(userB.id);
    expect(res.data.username).toBe(userB.username);
  });

  test('@tier1 auth: logout revokes Redis session and invalidates both Cookie and Bearer token', async () => {
    const user = await createIsolatedUser('logout');
    const savedToken = user.token;

    const logoutRes = await user.api.logout('cookie');
    expect(logoutRes.status).toBe(200);

    const clearCookieLine = logoutRes.setCookies.find((line) =>
      line.trim().toLowerCase().startsWith('access_token='),
    );
    if (clearCookieLine) {
      const parsed = parseSetCookieHeader(clearCookieLine);
      const maxAge = parsed.attributes.get('max-age');
      const expires = parsed.attributes.get('expires');
      expect(parsed.value === '' || maxAge === '0' || Boolean(expires)).toBe(true);
    }

    const meBearer = await user.api.me('none', {
      Authorization: `Bearer ${savedToken}`,
    });
    expect(meBearer.status).toBe(401);

    const meCookie = await user.api.me('none', {
      Cookie: `access_token=${savedToken}`,
    });
    expect(meCookie.status).toBe(401);
  });
});
