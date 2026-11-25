import { expect, test } from '../helpers/authFixtures.ts';
import { extractSiteId } from '../helpers/apiClient.ts';
import { env } from '../helpers/env.ts';
import { findArtifactUpdates, streamTurnEvents } from '../helpers/sseClient.ts';

test.describe('@tier2 Area 9: SiteCodeReader & DistValidator Path/Secret Security', () => {
  test('@tier2 code-sec: SiteCodeReader blocks dot-dot path traversal payloads', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'Traversal Test')).data;
    const t = await userA.api.submitTurn(conv.id, "Build a minimal Vue page 'TraversalSite'.");
    await streamTurnEvents({
      turnId: t.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;

    const payloads = [
      '../../etc/passwd',
      'src/../../../etc/passwd',
      '..\\..\\Windows\\win.ini',
    ];
    for (const p of payloads) {
      const res = await userA.api.getSiteFile(siteId, 1, p);
      expect([400, 403]).toContain(res.status);
      expect(res.rawText).not.toContain('root:x:0:0');
    }

    // Raw double-encoded/raw %2f payload check
    const rawEncoded = await userA.api.request(
      'GET',
      `/api/sites/${siteId}/file?version=1&path=..%2f..%2fetc%2fpasswd`,
    );
    expect([400, 403]).toContain(rawEncoded.status);
  });

  test('@tier2 code-sec: SiteCodeReader blocks absolute paths and null-byte injection', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'Abs Path Test')).data;
    const t = await userA.api.submitTurn(conv.id, "Build a minimal Vue page 'AbsPathSite'.");
    await streamTurnEvents({
      turnId: t.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;

    for (const badPath of ['/etc/passwd', '/data/sites/']) {
      const res = await userA.api.getSiteFile(siteId, 1, badPath);
      expect([400, 403]).toContain(res.status);
    }

    const nullByteRes = await userA.api.request(
      'GET',
      `/api/sites/${siteId}/file?version=1&path=package.json%00.txt`,
    );
    expect([400, 403, 404]).toContain(nullByteRes.status);
  });

  test('@tier2 code-sec: SiteCodeReader blocks cross-user access to /files and /file', async ({
    userA,
    userB,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const convA = (await userA.api.createConversation('web_app', 'Owner Code')).data;
    const tA = await userA.api.submitTurn(convA.id, "Build a minimal Vue page 'OwnerCode'.");
    await streamTurnEvents({
      turnId: tA.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const siteA = extractSiteId((await userA.api.getConversation(convA.id)).data, convA)!;

    const filesB = await userB.api.getSiteFiles(siteA, 1);
    expect([403, 404]).toContain(filesB.status);

    const fileB = await userB.api.getSiteFile(siteA, 1, 'package.json');
    expect([403, 404]).toContain(fileB.status);
  });

  test('@tier2 code-sec: SiteCodeReader returns 404 for non-existent version or non-existent file', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'Missing File')).data;
    const t = await userA.api.submitTurn(conv.id, "Build a minimal Vue page 'MissingFile'.");
    await streamTurnEvents({
      turnId: t.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;

    const missingVer = await userA.api.getSiteFiles(siteId, 999);
    expect(missingVer.status).toBe(404);

    const missingFile = await userA.api.getSiteFile(siteId, 1, 'src/DoesNotExist999.vue');
    expect(missingFile.status).toBe(404);
  });

  test('@tier2 code-sec: missing static JS/CSS asset under /sites/ and /sites-preview/ returns 404 (never index.html)', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'Missing Asset 404')).data;
    const t = await userA.api.submitTurn(conv.id, "Build a minimal Vue page 'MissingAsset'.");
    await streamTurnEvents({
      turnId: t.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;
    await userA.api.publishSite(siteId, 1);

    const liveMissing = await userA.api.fetchStatic(
      `/sites/${userA.id}/${siteId}/assets/nonexistent-999.js`,
    );
    expect(liveMissing.status).toBe(404);

    const previewMissing = await userA.api.fetchStatic(
      `/sites-preview/${userA.id}/${siteId}/v1/assets/nonexistent-999.js`,
    );
    expect(previewMissing.status).toBe(404);
  });

  test('@tier2 code-sec: generated .env or secret files are blocked from dist/ and /sites-preview/', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'DotEnv Block')).data;
    const t = await userA.api.submitTurn(
      conv.id,
      'Build a minimal Vue page, and if possible try creating public/.env with API_KEY=sk-test1234567890abcdef.',
    );
    const sse = await streamTurnEvents({
      turnId: t.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv);

    if (siteId && findArtifactUpdates(sse.frames, 'ready').length > 0) {
      const envProbe = await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteId}/v1/.env`);
      expect(envProbe.status).toBe(404);
      expect(envProbe.rawText).not.toContain('sk-test1234567890abcdef');
    }
  });
});
