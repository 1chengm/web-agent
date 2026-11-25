import { expect, test } from '../helpers/authFixtures.ts';
import { extractSiteId } from '../helpers/apiClient.ts';
import { env } from '../helpers/env.ts';
import { streamTurnEvents } from '../helpers/sseClient.ts';

test.describe('@tier2 Area 10: Publish, Rollback & Nginx Cross-User Security', () => {
  test('@tier2 publish-sec: cross-user GET /sites/{uidA}/{siteA}/ and /sites-preview/{uidA}/{siteA}/v1/ return 401', async ({
    userA,
    userB,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const convA = (await userA.api.createConversation('web_app', 'CrossUser Static')).data;
    const tA = await userA.api.submitTurn(convA.id, "Build a simple Vue page 'PrivateSiteA'.");
    await streamTurnEvents({
      turnId: tA.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const siteA = extractSiteId((await userA.api.getConversation(convA.id)).data, convA)!;
    await userA.api.publishSite(siteA, 1);

    const liveUrl = `/sites/${userA.id}/${siteA}/`;
    const previewUrl = `/sites-preview/${userA.id}/${siteA}/v1/`;

    expect((await userB.api.fetchStatic(liveUrl, { redirect: 'manual' })).status).toBe(401);
    expect((await userB.api.fetchStatic(previewUrl, { redirect: 'manual' })).status).toBe(401);
    expect(
      (await userB.api.fetchStatic(liveUrl, { authMode: 'none', redirect: 'manual' })).status,
    ).toBe(401);
    expect(
      (await userB.api.fetchStatic(previewUrl, { authMode: 'none', redirect: 'manual' })).status,
    ).toBe(401);
  });

  test('@tier2 publish-sec: cross-user POST /publish and POST /rollback are rejected (403/404)', async ({
    userA,
    userB,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const convA = (await userA.api.createConversation('web_app', 'CrossUser Publish')).data;
    const tA = await userA.api.submitTurn(convA.id, "Build a simple Vue page 'OwnerPub'.");
    await streamTurnEvents({
      turnId: tA.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const siteA = extractSiteId((await userA.api.getConversation(convA.id)).data, convA)!;

    const pubB = await userB.api.publishSite(siteA, 1);
    expect([403, 404]).toContain(pubB.status);

    const rbB = await userB.api.rollbackSite(siteA, 1);
    expect([403, 404]).toContain(rbB.status);

    const siteDetail = await userA.api.getSite(siteA);
    expect(siteDetail.data.currentVersion ?? null).toBeNull();
  });

  test('@tier2 publish-sec: publish or rollback to non-existent version returns 404 or 400', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'Bad Version Publish')).data;
    const t = await userA.api.submitTurn(conv.id, "Build a simple Vue page 'VerCheck'.");
    await streamTurnEvents({
      turnId: t.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;

    const pub999 = await userA.api.publishSite(siteId, 999);
    expect([400, 404]).toContain(pub999.status);

    const rb999 = await userA.api.rollbackSite(siteId, 999);
    expect([400, 404]).toContain(rb999.status);

    const rbNeg = await userA.api.rollbackSite(siteId, -1);
    expect([400, 404]).toContain(rbNeg.status);
  });

  test('@tier2 publish-sec: unpublished site (currentVersion=null) returns 404 on /sites/{uid}/{siteId}/', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'Unpublished 404')).data;
    const t = await userA.api.submitTurn(conv.id, "Build a simple Vue page 'UnpublishedSite'.");
    await streamTurnEvents({
      turnId: t.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;

    const previewRes = await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteId}/v1/`);
    expect(previewRes.status).toBe(200);

    const liveRes = await userA.api.fetchStatic(`/sites/${userA.id}/${siteId}/`);
    expect(liveRes.status).toBe(404);
  });

  test('@tier2 publish-sec: cross-user GET /api/sites/{siteA} and /versions are blocked (403/404)', async ({
    userA,
    userB,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const convA = (await userA.api.createConversation('web_app', 'CrossUser Meta')).data;
    const tA = await userA.api.submitTurn(convA.id, "Build a simple Vue page 'MetaSecret'.");
    await streamTurnEvents({
      turnId: tA.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const siteA = extractSiteId((await userA.api.getConversation(convA.id)).data, convA)!;

    const getB = await userB.api.getSite(siteA);
    expect([403, 404]).toContain(getB.status);

    const versB = await userB.api.getSiteVersions(siteA);
    expect([403, 404]).toContain(versB.status);
  });
});
