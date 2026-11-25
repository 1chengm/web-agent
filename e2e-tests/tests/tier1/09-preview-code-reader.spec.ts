import { expect, test } from '../helpers/authFixtures.ts';
import {
  extractSiteId,
  flattenFilePaths,
  normalizeArrayPayload,
} from '../helpers/apiClient.ts';
import { env, parseContainerIds, runOptionalHook } from '../helpers/env.ts';
import { findArtifactUpdates, streamTurnEvents } from '../helpers/sseClient.ts';

test.describe('@tier1 Area 9: Immutable Preview v{n}, SiteCodeReader & DistValidator', () => {
  test('@tier1 sites: GET /api/sites and GET /api/sites/{siteId} return accurate site metadata', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'Site Metadata')).data;
    const t1 = await userA.api.submitTurn(conv.id, "Build a simple Vue page 'SiteMeta-1'.");
    const sse = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(findArtifactUpdates(sse.frames, 'ready').length).toBeGreaterThanOrEqual(1);

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;
    const listRes = await userA.api.listSites();
    expect(listRes.status).toBe(200);
    const list = normalizeArrayPayload(listRes.data);
    expect(list.some((s) => s.id === siteId)).toBe(true);

    const detailRes = await userA.api.getSite(siteId);
    expect(detailRes.status).toBe(200);
    expect(detailRes.data.id).toBe(siteId);
    expect(detailRes.data.previewVersion).toBe(1);
    expect(detailRes.data.currentVersion ?? null).toBeNull();
    expect(detailRes.data.status).toBe('READY');
    expect(detailRes.data.previewUrl ?? '').toContain(`/sites-preview/${userA.id}/${siteId}/v1/`);
  });

  test('@tier1 sites: GET /api/sites/{siteId}/versions returns deploy_version history', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2);

    const conv = (await userA.api.createConversation('web_app', 'Version History')).data;
    const t1 = await userA.api.submitTurn(conv.id, "Build a Vue page titled 'VerHist-V1'.");
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const t2 = await userA.api.submitTurn(conv.id, "Change the title to 'VerHist-V2'.");
    await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;
    const versRes = await userA.api.getSiteVersions(siteId);
    expect(versRes.status).toBe(200);

    const versions = normalizeArrayPayload(versRes.data);
    expect(versions.length).toBeGreaterThanOrEqual(2);
    for (const v of [1, 2]) {
      const entry = versions.find((item) => item.version === v);
      expect(entry).toBeTruthy();
      expect(entry!.status).toBe('PREVIEW');
      expect((entry!.contentHash ?? '').length).toBeGreaterThan(8);
      expect(entry!.fileCount).toBeGreaterThan(0);
      expect(entry!.sizeBytes).toBeGreaterThan(0);
      expect(entry!.previewUrl ?? '').toContain(`/sites-preview/${userA.id}/${siteId}/v${v}/`);
    }
  });

  test('@tier1 sites: GET /api/sites/{siteId}/files returns recursive source file tree without node_modules', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'Code Tree')).data;
    const t1 = await userA.api.submitTurn(conv.id, "Build a Vue page 'CodeTree-1'.");
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;
    const filesRes = await userA.api.getSiteFiles(siteId, 1);
    expect(filesRes.status).toBe(200);

    const paths = flattenFilePaths(filesRes.data);
    expect(paths).toContain('package.json');
    expect(paths).toContain('index.html');
    expect(paths.some((p) => p.startsWith('src/'))).toBe(true);
    expect(paths.some((p) => p.includes('node_modules'))).toBe(false);
    expect(paths.some((p) => p === 'dist' || p.startsWith('dist/'))).toBe(false);
  });

  test('@tier1 sites: GET /api/sites/{siteId}/file returns source file content in <10ms without waking Docker', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'Code File Read')).data;
    const t1 = await userA.api.submitTurn(conv.id, "Build a Vue page 'CodeFile-1'.");
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;

    let beforeContainers = new Set<string>();
    if (env.dockerCheckCmd) {
      const hook = await runOptionalHook(env.dockerCheckCmd);
      beforeContainers = new Set(parseContainerIds(hook.stdout));
    }

    // Warm up HTTP connection before timing
    const warmup = await userA.api.getSiteFile(siteId, 1, 'package.json');
    expect(warmup.status).toBe(200);

    const readRes = await userA.api.getSiteFile(siteId, 1, 'package.json');
    expect(readRes.status).toBe(200);
    expect(readRes.data.path).toBe('package.json');
    const pkg = JSON.parse(readRes.data.content) as {
      dependencies?: Record<string, string>;
      devDependencies?: Record<string, string>;
    };
    expect(pkg.dependencies?.vue || pkg.devDependencies?.vue).toBeTruthy();
    expect(readRes.durationMs).toBeLessThan(env.codeReadMaxMs);

    if (env.dockerCheckCmd) {
      const afterHook = await runOptionalHook(env.dockerCheckCmd);
      for (const id of parseContainerIds(afterHook.stdout)) {
        expect(beforeContainers.has(id)).toBe(true);
      }
    }
  });

  test('@tier1 sites: built dist/index.html uses relative ./assets/ and zero external CDN scripts', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'Relative Assets')).data;
    const t1 = await userA.api.submitTurn(conv.id, "Build a styled Vue page 'RelativeAssets-1'.");
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;
    const basePreview = `/sites-preview/${userA.id}/${siteId}/v1/`;
    const htmlRes = await userA.api.fetchStatic(basePreview);
    expect(htmlRes.status).toBe(200);

    const html = htmlRes.rawText;
    expect(html).not.toMatch(/\bsrc=["']\/assets\//i);
    expect(html).not.toMatch(/\bhref=["']\/assets\//i);
    expect(html).not.toMatch(/<script[^>]+src=["']https?:\/\//i);

    const assetMatches = Array.from(html.matchAll(/(?:src|href)=["'](\.?\/?assets\/[^"']+)["']/gi));
    expect(assetMatches.length).toBeGreaterThan(0);
    for (const match of assetMatches) {
      const rel = match[1].replace(/^\.\//, '');
      const assetRes = await userA.api.fetchStatic(`${basePreview}${rel}`);
      expect(assetRes.status).toBe(200);
    }
  });

  test('@tier1 sites: preview v1 remains readable via immutable URL even after v2 is built and published', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2);

    const conv = (await userA.api.createConversation('web_app', 'Immutable V1')).data;
    const t1 = await userA.api.submitTurn(
      conv.id,
      "Build a Vue page with exact marker 'IMMUTABLE-MARKER-V1'.",
    );
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const t2 = await userA.api.submitTurn(
      conv.id,
      "Replace the marker with 'PUBLISHED-MARKER-V2'.",
    );
    await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;
    const pubRes = await userA.api.publishSite(siteId, 2);
    expect(pubRes.status).toBe(200);

    const v1Preview = await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteId}/v1/`);
    expect(v1Preview.status).toBe(200);
    const v1Pkg = await userA.api.getSiteFile(siteId, 1, 'package.json');
    expect(v1Pkg.status).toBe(200);
    const v1App = await userA.api.getSiteFile(siteId, 1, 'src/App.vue');
    if (v1App.status === 200) {
      expect(v1App.data.content).toContain('IMMUTABLE-MARKER-V1');
      expect(v1App.data.content).not.toContain('PUBLISHED-MARKER-V2');
    }

    const liveRes = await userA.api.fetchStatic(`/sites/${userA.id}/${siteId}/`);
    expect(liveRes.status).toBe(200);
  });
});
