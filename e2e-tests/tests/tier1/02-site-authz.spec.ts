import { expect, test, createIsolatedUser } from '../helpers/authFixtures.ts';
import { ApiClient, extractSiteId } from '../helpers/apiClient.ts';
import { env } from '../helpers/env.ts';
import { findArtifactUpdates, streamTurnEvents } from '../helpers/sseClient.ts';

test.describe('@tier1 Area 2: Internal Nginx Site Authz (/internal/site-authz & /_authz)', () => {
  test('@tier1 site-authz: returns 204 for owner on /sites/{uid}/{siteId}/ path', async ({
    userA,
  }) => {
    test.skip(!env.backendUrl, 'BACKEND_URL unset; direct /internal/site-authz skipped');

    const res = await userA.api.checkSiteAuthzDirect(`/sites/${userA.id}/123/`);
    expect(res.status).toBe(204);
    expect(res.rawText).toBe('');
  });

  test('@tier1 site-authz: returns 204 for owner on /sites-preview/{uid}/{siteId}/v{n}/ nested asset', async ({
    userA,
  }) => {
    test.skip(!env.backendUrl, 'BACKEND_URL unset; direct /internal/site-authz skipped');

    const res = await userA.api.checkSiteAuthzDirect(
      `/sites-preview/${userA.id}/45/v2/assets/index-abc123.js`,
    );
    expect(res.status).toBe(204);
  });

  test('@tier1 site-authz: returns 401 (never 302) for unauthenticated or missing cookie', async () => {
    test.skip(!env.backendUrl, 'BACKEND_URL unset; direct /internal/site-authz skipped');

    const anon = new ApiClient(env.baseUrl, env.backendUrl, 'none');
    const res = await anon.request('GET', '/internal/site-authz', {
      baseUrlOverride: env.backendUrl,
      authMode: 'none',
      redirect: 'manual',
      headers: {
        'X-Original-URI': '/sites/1/1/',
      },
    });
    expect(res.status).toBe(401);
    expect(res.headers.get('location')).toBeNull();
  });

  test('@tier1 site-authz: returns 401 after logout revokes Redis session', async () => {
    test.skip(!env.backendUrl, 'BACKEND_URL unset; direct /internal/site-authz skipped');

    const user = await createIsolatedUser('authz_rev');
    const savedCookie = user.api.cookies.get('access_token') ?? user.token;

    const beforeLogout = await user.api.checkSiteAuthzDirect(
      `/sites/${user.id}/1/`,
      savedCookie,
    );
    expect(beforeLogout.status).toBe(204);

    const logoutRes = await user.api.logout('cookie');
    expect(logoutRes.status).toBe(200);

    const afterLogout = await user.api.checkSiteAuthzDirect(
      `/sites/${user.id}/1/`,
      savedCookie,
    );
    expect(afterLogout.status).toBe(401);
    expect(afterLogout.headers.get('location')).toBeNull();
  });

  test('@tier1 site-authz: Nginx /_authz authorizes owner end-to-end on real /sites-preview/ build', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const convRes = await userA.api.createConversation('web_app', 'Authz Preview Build');
    expect([200, 201]).toContain(convRes.status);
    const convId = convRes.data.id;

    const turnRes = await userA.api.submitTurn(
      convId,
      'Build a minimal single-page hello world Vue app titled AuthzHello-1.',
    );
    expect([200, 201, 202]).toContain(turnRes.status);

    const sse = await streamTurnEvents({
      turnId: turnRes.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(sse.status).toBe(200);

    const ready = findArtifactUpdates(sse.frames, 'ready').at(-1);
    expect(ready).toBeTruthy();

    const detail = await userA.api.getConversation(convId);
    const siteId =
      extractSiteId(detail.data, convRes.data) ??
      Number((ready?.data.meta as Record<string, unknown> | undefined)?.siteId);
    expect(siteId).toBeGreaterThan(0);

    const previewUrl =
      (ready?.data.previewUrl as string | undefined) ??
      `/sites-preview/${userA.id}/${siteId}/v1/`;
    const previewRes = await userA.api.fetchStatic(previewUrl, { authMode: 'cookie' });
    expect(previewRes.status).toBe(200);
    expect(previewRes.headers.get('content-type') ?? '').toContain('text/html');
  });
});
