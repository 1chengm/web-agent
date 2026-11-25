import { expect, test } from '../helpers/authFixtures.ts';
import { extractSiteId, flattenFilePaths, normalizeArrayPayload } from '../helpers/apiClient.ts';
import { env, parseContainerIds, runOptionalHook } from '../helpers/env.ts';
import { findArtifactUpdates, streamTurnEvents } from '../helpers/sseClient.ts';

test.describe('@tier3 Pairwise: Versioning, Publish/Rollback & SiteCodeReader', () => {
  test('@tier3 T3-08: sequential v1 -> v2 iterative build with incremental dependency keeps v1 preview immutable', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2);

    const conv = (await userA.api.createConversation('web_app', 'Snapshot V1 V2')).data;
    const t1 = await userA.api.submitTurn(
      conv.id,
      "Build a minimalist weather card Vue app with title 'SKYLINE-V1'.",
    );
    const sse1 = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(findArtifactUpdates(sse1.frames, 'ready').at(-1)?.data.version).toBe(1);

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;
    const v1Html = await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteId}/v1/`);
    expect(v1Html.status).toBe(200);

    const t2 = await userA.api.submitTurn(
      conv.id,
      "Upgrade the app to v2: install 'dayjs' via pnpm add dayjs to format the date and change the title to 'SKYLINE-V2-PRO'.",
    );
    const sse2 = await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(findArtifactUpdates(sse2.frames, 'ready').at(-1)?.data.version).toBe(2);

    const v1After = await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteId}/v1/`);
    const v2After = await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteId}/v2/`);
    expect(v1After.status).toBe(200);
    expect(v2After.status).toBe(200);
    expect(v1After.rawText).toBe(v1Html.rawText);

    const v1App = await userA.api.getSiteFile(siteId, 1, 'src/App.vue');
    const v2App = await userA.api.getSiteFile(siteId, 2, 'src/App.vue');
    if (v1App.status === 200 && v2App.status === 200) {
      expect(v1App.data.content).toContain('SKYLINE-V1');
      expect(v1App.data.content).not.toContain('SKYLINE-V2-PRO');
      expect(v2App.data.content).toContain('SKYLINE-V2-PRO');
    }

    const versions = normalizeArrayPayload((await userA.api.getSiteVersions(siteId)).data);
    const ver1 = versions.find((v) => v.version === 1)!;
    const ver2 = versions.find((v) => v.version === 2)!;
    expect(ver1.contentHash).not.toBe(ver2.contentHash);
  });

  test('@tier3 T3-09: publish v2 -> rollback v1 updates /sites/ while keeping /sites-preview/.../v2/ intact', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2);

    const conv = (await userA.api.createConversation('web_app', 'Publish Rollback Pair')).data;
    const t1 = await userA.api.submitTurn(
      conv.id,
      "Build a Vue page displaying marker 'MARKER-ALPHA-V1'.",
    );
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const t2 = await userA.api.submitTurn(
      conv.id,
      "Replace the marker with 'MARKER-BETA-V2'.",
    );
    await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;
    const v1Html = (await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteId}/v1/`)).rawText;
    const v2Html = (await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteId}/v2/`)).rawText;

    const pub = await userA.api.publishSite(siteId);
    expect(pub.status).toBe(200);
    expect(pub.data.currentVersion).toBe(2);

    const liveV2 = await userA.api.fetchStatic(`/sites/${userA.id}/${siteId}/`);
    expect(liveV2.status).toBe(200);
    expect(liveV2.rawText).toBe(v2Html);

    const rb = await userA.api.rollbackSite(siteId, 1);
    expect(rb.status).toBe(200);
    expect(rb.data.currentVersion).toBe(1);

    const liveV1 = await userA.api.fetchStatic(`/sites/${userA.id}/${siteId}/`);
    expect(liveV1.status).toBe(200);
    expect(liveV1.rawText).toBe(v1Html);
    expect((liveV1.headers.get('cache-control') ?? '').toLowerCase()).toContain('no-cache');

    const previewV2StillIntact = await userA.api.fetchStatic(
      `/sites-preview/${userA.id}/${siteId}/v2/`,
    );
    expect(previewV2StillIntact.status).toBe(200);
    expect(previewV2StillIntact.rawText).toBe(v2Html);

    const versions = normalizeArrayPayload((await userA.api.getSiteVersions(siteId)).data);
    expect(versions.find((v) => v.version === 1)?.status).toBe('ACTIVE');
    expect(versions.find((v) => v.version === 2)?.status).not.toBe('ACTIVE');
  });

  test('@tier3 T3-10: SiteCodeReader /files & /file across v1 vs v2 proves immutable source snapshot & zero Docker wake', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2);

    const conv = (await userA.api.createConversation('web_app', 'Code Snapshot Pair')).data;
    const t1 = await userA.api.submitTurn(conv.id, "Build a Vue page 'CODE-VER-1'.");
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const t2 = await userA.api.submitTurn(conv.id, "Change the title to 'CODE-VER-2'.");
    await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;

    let beforeContainers = new Set<string>();
    if (env.dockerCheckCmd) {
      beforeContainers = new Set(
        parseContainerIds((await runOptionalHook(env.dockerCheckCmd)).stdout),
      );
    }

    const files1 = flattenFilePaths((await userA.api.getSiteFiles(siteId, 1)).data);
    const files2 = flattenFilePaths((await userA.api.getSiteFiles(siteId, 2)).data);
    expect(files1).toContain('package.json');
    expect(files2).toContain('package.json');

    const entryVue = files1.find((p) => p.endsWith('App.vue')) ?? 'src/App.vue';
    const src1 = await userA.api.getSiteFile(siteId, 1, entryVue);
    const src2 = await userA.api.getSiteFile(siteId, 2, entryVue);
    expect(src1.status).toBe(200);
    expect(src2.status).toBe(200);
    expect(src1.data.content).toContain('CODE-VER-1');
    expect(src1.data.content).not.toContain('CODE-VER-2');
    expect(src2.data.content).toContain('CODE-VER-2');

    const trav = await userA.api.getSiteFile(siteId, 1, '../../etc/passwd');
    expect([400, 403, 404]).toContain(trav.status);

    if (env.dockerCheckCmd) {
      const afterContainers = parseContainerIds(
        (await runOptionalHook(env.dockerCheckCmd)).stdout,
      );
      for (const id of afterContainers) {
        expect(beforeContainers.has(id)).toBe(true);
      }
    }
  });

  test('@tier3 T3-11: DistValidator & Vite base ./ contract verified end-to-end across v1/v2 preview & publish', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2);

    const conv = (await userA.api.createConversation('web_app', 'Vite Base Contract')).data;
    const t1 = await userA.api.submitTurn(conv.id, "Build a Vue page 'BaseContract-V1'.");
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const t2 = await userA.api.submitTurn(conv.id, "Update title to 'BaseContract-V2'.");
    await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;
    await userA.api.publishSite(siteId, 2);

    const files = flattenFilePaths((await userA.api.getSiteFiles(siteId, 2)).data);
    const viteCfgPath = files.find((p) => /^vite\.config\.(ts|js|mjs)$/i.test(p));
    if (viteCfgPath) {
      const cfg = await userA.api.getSiteFile(siteId, 2, viteCfgPath);
      expect(cfg.status).toBe(200);
      expect(cfg.data.content).toMatch(/base\s*:\s*['"]\.\/['"]/);
    }

    const roots = [
      `/sites-preview/${userA.id}/${siteId}/v1/`,
      `/sites-preview/${userA.id}/${siteId}/v2/`,
      `/sites/${userA.id}/${siteId}/`,
    ];

    for (const root of roots) {
      const htmlRes = await userA.api.fetchStatic(root);
      expect(htmlRes.status).toBe(200);
      expect(htmlRes.rawText).not.toMatch(/\b(?:src|href)=["']\/assets\//i);
      expect(htmlRes.rawText).not.toMatch(/<script[^>]+src=["']https?:\/\//i);

      const assets = Array.from(
        htmlRes.rawText.matchAll(/(?:src|href)=["'](\.?\/?assets\/[^"']+)["']/gi),
      );
      expect(assets.length).toBeGreaterThan(0);
      for (const m of assets) {
        const assetRes = await userA.api.fetchStatic(`${root}${m[1].replace(/^\.\//, '')}`);
        expect(assetRes.status).toBe(200);
        expect((assetRes.headers.get('cache-control') ?? '').toLowerCase()).toContain('immutable');
      }
    }
  });
});
