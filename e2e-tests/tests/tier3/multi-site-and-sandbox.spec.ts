import { expect, test } from '../helpers/authFixtures.ts';
import { extractSiteId, flattenFilePaths, normalizeArrayPayload } from '../helpers/apiClient.ts';
import { env } from '../helpers/env.ts';
import { collectText, findArtifactUpdates, streamTurnEvents } from '../helpers/sseClient.ts';

test.describe('@tier3 Pairwise: Multi-Site & Sandbox Isolation', () => {
  test('@tier3 T3-05: two web_app conversations per user isolate webapp:site-{siteId} previews, publishes, and files', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2);

    const conv1 = (await userA.api.createConversation('web_app', 'Astronomy')).data;
    const t1 = await userA.api.submitTurn(
      conv1.id,
      "Build a Vue page for 'Alpha Astronomy Club' with stargazing events.",
    );
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const siteA = extractSiteId((await userA.api.getConversation(conv1.id)).data, conv1)!;
    expect((await userA.api.publishSite(siteA, 1)).status).toBe(200);

    const conv2 = (await userA.api.createConversation('web_app', 'Bakery')).data;
    const t2 = await userA.api.submitTurn(
      conv2.id,
      "Build a Vue page for 'Beta Bakery Shop' with sourdough menu.",
    );
    await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const siteB = extractSiteId((await userA.api.getConversation(conv2.id)).data, conv2)!;
    expect((await userA.api.publishSite(siteB, 1)).status).toBe(200);

    expect(siteA).not.toBe(siteB);
    const allSites = normalizeArrayPayload((await userA.api.listSites()).data);
    expect(allSites.map((s) => s.id)).toEqual(expect.arrayContaining([siteA, siteB]));

    const filesA = flattenFilePaths((await userA.api.getSiteFiles(siteA, 1)).data);
    let srcA = (await userA.api.fetchStatic(`/sites/${userA.id}/${siteA}/`)).rawText;
    for (const f of filesA.filter((p) => p.endsWith('.vue'))) {
      const r = await userA.api.getSiteFile(siteA, 1, f);
      if (r.status === 200) srcA += `\n${r.data.content}`;
    }

    const filesB = flattenFilePaths((await userA.api.getSiteFiles(siteB, 1)).data);
    let srcB = (await userA.api.fetchStatic(`/sites/${userA.id}/${siteB}/`)).rawText;
    for (const f of filesB.filter((p) => p.endsWith('.vue'))) {
      const r = await userA.api.getSiteFile(siteB, 1, f);
      if (r.status === 200) srcB += `\n${r.data.content}`;
    }

    expect(srcA.toLowerCase()).toContain('astronomy');
    expect(srcA.toLowerCase()).not.toContain('beta bakery');
    expect(srcB.toLowerCase()).toContain('bakery');
    expect(srcB.toLowerCase()).not.toContain('alpha astronomy');

    const siteADetail = await userA.api.getSite(siteA);
    expect(siteADetail.data.currentVersion).toBe(1);
    expect((await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteA}/v1/`)).status).toBe(
      200,
    );
    expect((await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteB}/v1/`)).status).toBe(
      200,
    );
  });

  test('@tier3 T3-06: single-user concurrent sandbox rate limit across 2 web_app conversations', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2);

    const conv1 = (await userA.api.createConversation('web_app', 'Race 1')).data;
    const conv2 = (await userA.api.createConversation('web_app', 'Race 2')).data;

    const t1 = await userA.api.submitTurn(
      conv1.id,
      "Build a multi-section Vue app titled 'ConcurrentPrimary-1'.",
    );
    expect([200, 201, 202]).toContain(t1.status);

    // Wait for web-builder start on turn1 before submitting turn2
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      stopOnType: 'tool_start',
      timeoutMs: 45_000,
    });

    const t2 = await userA.api.submitTurn(
      conv2.id,
      "Build a Vue app titled 'ConcurrentSecondary-2'.",
    );

    const sse1 = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(findArtifactUpdates(sse1.frames, 'ready').length).toBeGreaterThanOrEqual(1);

    if (t2.status >= 200 && t2.status < 300 && t2.data?.turnId) {
      const sse2 = await streamTurnEvents({
        turnId: t2.data.turnId,
        cookieHeader: userA.api.cookieHeader,
        timeoutMs: env.buildTimeoutMs,
      });
      expect(sse2.frames.at(-1)?.type).toBe('turn_end');
    } else {
      expect([409, 429]).toContain(t2.status);
    }

    const site1 = extractSiteId((await userA.api.getConversation(conv1.id)).data, conv1)!;
    const app1 = await userA.api.getSiteFile(site1, 1, 'src/App.vue');
    if (app1.status === 200) {
      expect(app1.data.content).not.toContain('ConcurrentSecondary-2');
    }
  });

  test('@tier3 T3-07: web_app conversational discussion turn before build turn preserves single-site binding', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'Discuss Then Build')).data;

    const t1 = await userA.api.submitTurn(
      conv.id,
      'Before building anything, list 3 design principles for a minimalist blog in plain text only. Do not build yet.',
    );
    const sse1 = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse1.frames.at(-1)?.data.finishReason).toBe('stop');
    expect(collectText(sse1.frames).length).toBeGreaterThan(10);
    expect(findArtifactUpdates(sse1.frames, 'ready')).toHaveLength(0);

    const midDetail = await userA.api.getConversation(conv.id);
    const boundSiteId = extractSiteId(midDetail.data, conv);
    if (boundSiteId) {
      const siteInfo = await userA.api.getSite(boundSiteId);
      expect(siteInfo.data.previewVersion ?? null).toBeNull();
    }

    const t2 = await userA.api.submitTurn(conv.id, 'Now build the minimalist blog website.');
    const sse2 = await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(findArtifactUpdates(sse2.frames, 'ready').length).toBeGreaterThanOrEqual(1);

    const finalDetail = await userA.api.getConversation(conv.id);
    const finalSiteId = extractSiteId(finalDetail.data, conv)!;
    expect(finalSiteId).toBeGreaterThan(0);
    if (boundSiteId) {
      expect(finalSiteId).toBe(boundSiteId);
    }
  });
});
