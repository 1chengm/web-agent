import { expect, test, createIsolatedUser } from '../helpers/authFixtures.ts';
import { extractSiteId } from '../helpers/apiClient.ts';
import { env } from '../helpers/env.ts';
import { streamTurnEvents } from '../helpers/sseClient.ts';

test.describe('@tier3 Pairwise: Auth & Nginx Security', () => {
  test('@tier3 T3-15: logout invalidates JWT session across REST Bearer, Cookie SSE, and Nginx /_authz', async () => {
    test.setTimeout(env.buildTimeoutMs);

    const user = await createIsolatedUser('logout_all');
    const savedBearer = user.token;
    const savedCookie = user.api.cookies.get('access_token') ?? user.token;

    const conv = (await user.api.createConversation('web_app', 'Logout Security')).data;
    const t1 = await user.api.submitTurn(conv.id, "Build a simple Vue page 'LogoutSec'.");
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: user.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const siteId = extractSiteId((await user.api.getConversation(conv.id)).data, conv)!;
    await user.api.publishSite(siteId, 1);

    expect((await user.api.me('bearer')).status).toBe(200);
    expect((await user.api.getSite(siteId)).status).toBe(200);
    expect((await user.api.fetchStatic(`/sites/${user.id}/${siteId}/`)).status).toBe(200);
    expect((await user.api.fetchStatic(`/sites-preview/${user.id}/${siteId}/v1/`)).status).toBe(200);

    const logoutRes = await user.api.logout('cookie');
    expect(logoutRes.status).toBe(200);

    expect(
      (await user.api.me('none', { Authorization: `Bearer ${savedBearer}` })).status,
    ).toBe(401);

    const sseAfterLogout = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: `access_token=${savedCookie}`,
      timeoutMs: 10_000,
    });
    expect(sseAfterLogout.status).toBe(401);

    expect(
      (
        await user.api.fetchStatic(`/sites/${user.id}/${siteId}/`, {
          cookieOverride: savedCookie,
          redirect: 'manual',
        })
      ).status,
    ).toBe(401);
    expect(
      (
        await user.api.fetchStatic(`/sites-preview/${user.id}/${siteId}/v1/`, {
          cookieOverride: savedCookie,
          redirect: 'manual',
        })
      ).status,
    ).toBe(401);

    if (env.backendUrl) {
      const directAuthz = await user.api.checkSiteAuthzDirect(
        `/sites/${user.id}/${siteId}/`,
        savedCookie,
      );
      expect(directAuthz.status).toBe(401);
    }
  });

  test('@tier3 T3-16: cross-user session swap & Nginx trailing-slash/CSP/404 enforcement on /sites/ & /sites-preview/', async ({
    userA,
    userB,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2);

    const convA = (await userA.api.createConversation('web_app', 'Nginx Sec A')).data;
    const tA = await userA.api.submitTurn(convA.id, "Build a simple Vue page 'SiteASec'.");
    await streamTurnEvents({
      turnId: tA.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const siteA = extractSiteId((await userA.api.getConversation(convA.id)).data, convA)!;
    await userA.api.publishSite(siteA, 1);

    const convB = (await userB.api.createConversation('web_app', 'Nginx Sec B')).data;
    const tB = await userB.api.submitTurn(convB.id, "Build a simple Vue page 'SiteBSec'.");
    await streamTurnEvents({
      turnId: tB.data.turnId,
      cookieHeader: userB.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const siteB = extractSiteId((await userB.api.getConversation(convB.id)).data, convB)!;
    await userB.api.publishSite(siteB, 1);

    const redirLive = await userA.api.fetchStatic(`/sites/${userA.id}/${siteA}`, {
      redirect: 'manual',
    });
    expect(redirLive.status).toBe(302);
    expect(redirLive.headers.get('location')).toMatch(new RegExp(`/sites/${userA.id}/${siteA}/$`));

    const redirPrev = await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteA}/v1`, {
      redirect: 'manual',
    });
    expect(redirPrev.status).toBe(302);

    const ownerLive = await userA.api.fetchStatic(`/sites/${userA.id}/${siteA}/`);
    expect(ownerLive.status).toBe(200);
    const csp = (ownerLive.headers.get('content-security-policy') ?? '').toLowerCase();
    expect(csp).toContain("connect-src 'none'");
    expect(csp).toContain("form-action 'none'");
    expect(csp).toContain("object-src 'none'");
    expect(csp).toContain("base-uri 'self'");
    expect(csp).toContain("frame-ancestors 'self'");

    const missingAsset = await userA.api.fetchStatic(
      `/sites/${userA.id}/${siteA}/assets/does-not-exist.js`,
    );
    expect(missingAsset.status).toBe(404);

    // User B blocked on User A's paths, allowed on User B's own path
    expect(
      (await userB.api.fetchStatic(`/sites/${userA.id}/${siteA}/`, { redirect: 'manual' })).status,
    ).toBe(401);
    expect(
      (
        await userB.api.fetchStatic(`/sites-preview/${userA.id}/${siteA}/v1/`, {
          redirect: 'manual',
        })
      ).status,
    ).toBe(401);
    expect((await userB.api.fetchStatic(`/sites/${userB.id}/${siteB}/`)).status).toBe(200);
  });
});
