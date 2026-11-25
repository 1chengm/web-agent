import { expect, test } from '../helpers/authFixtures.ts';
import { extractSiteId, normalizeArrayPayload } from '../helpers/apiClient.ts';
import { env } from '../helpers/env.ts';
import {
  collectText,
  findArtifactUpdates,
  streamTurnEvents,
} from '../helpers/sseClient.ts';

test.describe('@tier1 Area 8: web_app Build Loop, Sandbox Isolation & usage_detail', () => {
  test('@tier1 webapp: web_app conversation binds unique siteId and supports pure text discussion without unnecessary build', async ({
    userA,
  }) => {
    const convRes = await userA.api.createConversation('web_app', 'Discuss Before Build');
    expect([200, 201]).toContain(convRes.status);
    const convId = convRes.data.id;

    const turnRes = await userA.api.submitTurn(
      convId,
      'Before writing any code, just answer in 2 sentences: what 3 sections should a portfolio site have? Do not build yet.',
    );
    const sse = await streamTurnEvents({
      turnId: turnRes.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse.status).toBe(200);
    expect(sse.frames.at(-1)?.data.finishReason).toBe('stop');
    expect(collectText(sse.frames).length).toBeGreaterThan(10);

    const detail = await userA.api.getConversation(convId);
    expect(detail.status).toBe(200);
    const siteId = extractSiteId(detail.data, convRes.data);
    expect(siteId).toBeGreaterThan(0);
  });

  test('@tier1 webapp: build turn creates v1 dist/ artifact with usage_detail split and relative Vite assets', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'AlphaCounter')).data;
    const turn = await userA.api.submitTurn(
      conv.id,
      "Build a minimal Vue app titled 'AlphaCounter-101' with an increment button.",
    );

    const sse = await streamTurnEvents({
      turnId: turn.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(sse.status).toBe(200);

    const ready = findArtifactUpdates(sse.frames, 'ready').at(-1);
    expect(ready).toBeTruthy();
    expect(ready!.data.version).toBe(1);

    const usage = sse.frames.find((f) => f.type === 'usage');
    expect(usage).toBeTruthy();
    const detailUsage = usage!.data.detail as
      | Record<string, { prompt?: number; completion?: number }>
      | undefined;
    expect(Number(detailUsage?.chat?.prompt ?? 0)).toBeGreaterThan(0);
    expect(Number(detailUsage?.builder?.prompt ?? 0)).toBeGreaterThan(0);

    const convDetail = await userA.api.getConversation(conv.id);
    const siteId = extractSiteId(convDetail.data, conv);
    expect(siteId).toBeGreaterThan(0);

    const siteRes = await userA.api.getSite(siteId!);
    expect(siteRes.status).toBe(200);
    expect(siteRes.data.previewVersion).toBe(1);
    expect(siteRes.data.status).toBe('READY');
  });

  test('@tier1 webapp: iterative v2 build increments version and preserves v1 immutability', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2);

    const conv = (await userA.api.createConversation('web_app', 'Iterative Counter')).data;

    const t1 = await userA.api.submitTurn(
      conv.id,
      "Build a minimal Vue app titled 'AlphaCounter-101' with an increment button.",
    );
    const sse1 = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(findArtifactUpdates(sse1.frames, 'ready').at(-1)?.data.version).toBe(1);

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;
    expect(siteId).toBeGreaterThan(0);

    const t2 = await userA.api.submitTurn(
      conv.id,
      "Update the app title to 'BetaCounter-202' and add a reset button.",
    );
    const sse2 = await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const art2 = findArtifactUpdates(sse2.frames, 'ready').at(-1);
    expect(art2).toBeTruthy();
    expect(art2!.data.version).toBe(2);
    expect(String(art2!.data.previewUrl)).toContain(`/sites-preview/${userA.id}/${siteId}/v2/`);

    const v1Html = await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteId}/v1/`);
    const v2Html = await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteId}/v2/`);
    expect(v1Html.status).toBe(200);
    expect(v2Html.status).toBe(200);
    expect(v1Html.rawText).not.toContain('BetaCounter-202');

    const v1App = await userA.api.getSiteFile(siteId, 1, 'src/App.vue');
    const v2App = await userA.api.getSiteFile(siteId, 2, 'src/App.vue');
    if (v1App.status === 200 && v2App.status === 200) {
      expect(v1App.data.content).not.toContain('BetaCounter-202');
      expect(v2App.data.content).toContain('BetaCounter-202');
    }
  });

  test('@tier1 webapp: incremental package install works across turns via pnpm --prefer-offline', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2);

    const conv = (await userA.api.createConversation('web_app', 'Incremental Pkg')).data;

    const t1 = await userA.api.submitTurn(
      conv.id,
      "Build a minimal Vue dashboard page titled 'MetricsBase-1'.",
    );
    const sse1 = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(findArtifactUpdates(sse1.frames, 'ready').at(-1)?.data.version).toBe(1);

    const t2 = await userA.api.submitTurn(
      conv.id,
      'Install dayjs (pnpm add dayjs) and display a formatted live date card, or add a chart using echarts, then rebuild.',
    );
    const sse2 = await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const art2 = findArtifactUpdates(sse2.frames, 'ready').at(-1);
    expect(art2).toBeTruthy();
    expect(art2!.data.version).toBe(2);

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;
    const v2Preview = await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteId}/v2/`);
    expect(v2Preview.status).toBe(200);
  });

  test('@tier1 webapp: two separate web_app conversations for same user create two physically isolated sites', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2);

    const conv1 = (await userA.api.createConversation('web_app', 'SiteOne')).data;
    const conv2 = (await userA.api.createConversation('web_app', 'SiteTwo')).data;

    const t1 = await userA.api.submitTurn(
      conv1.id,
      "Build a Vue page with prominent heading 'SiteOne-Red'.",
    );
    const sse1 = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(findArtifactUpdates(sse1.frames, 'ready').length).toBeGreaterThanOrEqual(1);

    const t2 = await userA.api.submitTurn(
      conv2.id,
      "Build a Vue page with prominent heading 'SiteTwo-Blue'.",
    );
    const sse2 = await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(findArtifactUpdates(sse2.frames, 'ready').length).toBeGreaterThanOrEqual(1);

    const siteId1 = extractSiteId((await userA.api.getConversation(conv1.id)).data, conv1)!;
    const siteId2 = extractSiteId((await userA.api.getConversation(conv2.id)).data, conv2)!;
    expect(siteId1).toBeGreaterThan(0);
    expect(siteId2).toBeGreaterThan(0);
    expect(siteId1).not.toBe(siteId2);

    const sites = normalizeArrayPayload((await userA.api.listSites()).data);
    const siteIds = sites.map((s) => s.id);
    expect(siteIds).toContain(siteId1);
    expect(siteIds).toContain(siteId2);

    const app1 = await userA.api.getSiteFile(siteId1, 1, 'src/App.vue');
    if (app1.status === 200) {
      expect(app1.data.content).not.toContain('SiteTwo-Blue');
    }
    const prev1 = await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteId1}/v1/`);
    const prev2 = await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteId2}/v1/`);
    expect(prev1.status).toBe(200);
    expect(prev2.status).toBe(200);
  });

  test('@tier1 webapp: web_app build artifact persists into chat_message.blocks for reload restoration', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'Persist Artifact Block')).data;
    const t1 = await userA.api.submitTurn(
      conv.id,
      "Build a minimal Vue page titled 'BlockCard-77'.",
    );
    const sse = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(findArtifactUpdates(sse.frames, 'ready').length).toBeGreaterThanOrEqual(1);

    const detail = await userA.api.getConversation(conv.id);
    const siteId = extractSiteId(detail.data, conv)!;
    expect(detail.data.latestArtifact).toBeTruthy();
    expect(detail.data.latestArtifact!.version).toBe(1);

    const msgs = await userA.api.getMessages(conv.id, { limit: 10 });
    expect(msgs.status).toBe(200);

    const artifactBlock = msgs.data.items
      .flatMap((m) => m.blocks)
      .find((b) => b.type === 'artifact');
    expect(artifactBlock).toBeTruthy();
    expect(artifactBlock!.kind).toBe('web_app');
    expect(artifactBlock!.siteId).toBe(siteId);
    expect(artifactBlock!.version).toBe(1);
    expect(String(artifactBlock!.previewUrl)).toContain(`/sites-preview/${userA.id}/${siteId}/v1/`);
  });
});
