import { expect, test } from '../helpers/authFixtures.ts';
import { extractSiteId, normalizeArrayPayload } from '../helpers/apiClient.ts';
import { env } from '../helpers/env.ts';
import { streamTurnEvents } from '../helpers/sseClient.ts';
import { attachErrorWatchers } from '../helpers/uiHelpers.ts';

test.describe('@tier1 Area 10: Publish, Rollback, Atomic current, Nginx CSP & Caching', () => {
  test('@tier1 publish: POST /api/sites/{siteId}/publish activates latest preview version at /sites/{uid}/{siteId}/', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'Publish V1')).data;
    const t1 = await userA.api.submitTurn(conv.id, "Build a Vue page titled 'PublishLive-1'.");
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;
    const pubRes = await userA.api.publishSite(siteId);
    expect(pubRes.status).toBe(200);
    expect(pubRes.data.siteId).toBe(siteId);
    expect(pubRes.data.currentVersion).toBe(1);
    expect(pubRes.data.publishUrl).toBe(`/sites/${userA.id}/${siteId}/`);

    const liveRes = await userA.api.fetchStatic(`/sites/${userA.id}/${siteId}/`);
    expect(liveRes.status).toBe(200);
    expect(liveRes.headers.get('content-type') ?? '').toContain('text/html');

    const versions = normalizeArrayPayload((await userA.api.getSiteVersions(siteId)).data);
    const v1 = versions.find((v) => v.version === 1);
    expect(v1?.status).toBe('ACTIVE');
  });

  test('@tier1 publish: POST /api/sites/{siteId}/rollback atomically switches current back to v1', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2);

    const conv = (await userA.api.createConversation('web_app', 'Rollback Test')).data;
    const t1 = await userA.api.submitTurn(conv.id, "Build a Vue page 'RollbackAlpha-V1'.");
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const t2 = await userA.api.submitTurn(conv.id, "Update title to 'RollbackBeta-V2'.");
    await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;
    expect((await userA.api.publishSite(siteId, 2)).status).toBe(200);

    const v1Html = (await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteId}/v1/`)).rawText;
    const v2Html = (await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteId}/v2/`)).rawText;

    const rbRes = await userA.api.rollbackSite(siteId, 1);
    expect(rbRes.status).toBe(200);
    expect(rbRes.data.siteId).toBe(siteId);
    expect(rbRes.data.currentVersion).toBe(1);

    const liveAfterRb = await userA.api.fetchStatic(`/sites/${userA.id}/${siteId}/`);
    expect(liveAfterRb.status).toBe(200);
    expect(liveAfterRb.rawText).toBe(v1Html);
    if (v1Html !== v2Html) {
      expect(liveAfterRb.rawText).not.toBe(v2Html);
    }

    const versions = normalizeArrayPayload((await userA.api.getSiteVersions(siteId)).data);
    expect(versions.find((v) => v.version === 1)?.status).toBe('ACTIVE');
    expect(versions.find((v) => v.version === 2)?.status).toBe('ROLLED_BACK');
  });

  test('@tier1 nginx: missing trailing slash on /sites/{uid}/{siteId} and /sites-preview/{uid}/{siteId}/v1 returns 302', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'Trailing Slash 302')).data;
    const t1 = await userA.api.submitTurn(conv.id, "Build a simple Vue page 'SlashTest'.");
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;
    await userA.api.publishSite(siteId, 1);

    const siteNoSlash = await userA.api.fetchStatic(`/sites/${userA.id}/${siteId}`, {
      redirect: 'manual',
    });
    expect(siteNoSlash.status).toBe(302);
    expect(siteNoSlash.headers.get('location') ?? '').toMatch(
      new RegExp(`/sites/${userA.id}/${siteId}/$`),
    );

    const previewNoSlash = await userA.api.fetchStatic(
      `/sites-preview/${userA.id}/${siteId}/v1`,
      { redirect: 'manual' },
    );
    expect(previewNoSlash.status).toBe(302);
    expect(previewNoSlash.headers.get('location') ?? '').toMatch(
      new RegExp(`/sites-preview/${userA.id}/${siteId}/v1/$`),
    );
  });

  test('@tier1 nginx: HTML responses carry Cache-Control no-cache/no-store and strict CSP header', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'HTML CSP Headers')).data;
    const t1 = await userA.api.submitTurn(conv.id, "Build a simple Vue page 'CspHtml'.");
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;
    await userA.api.publishSite(siteId, 1);

    for (const url of [
      `/sites/${userA.id}/${siteId}/`,
      `/sites-preview/${userA.id}/${siteId}/v1/`,
    ]) {
      const res = await userA.api.fetchStatic(url);
      expect(res.status).toBe(200);

      const cc = (res.headers.get('cache-control') ?? '').toLowerCase();
      expect(cc).toContain('no-cache');
      expect(cc).toContain('no-store');
      expect(cc).toContain('must-revalidate');

      const csp = (res.headers.get('content-security-policy') ?? '').toLowerCase();
      expect(csp).toContain("connect-src 'none'");
      expect(csp).toContain("form-action 'none'");
      expect(csp).toContain("object-src 'none'");
      expect(csp).toContain("base-uri 'self'");
      expect(csp).toContain("frame-ancestors 'self'");
    }
  });

  test('@tier1 nginx: hashed JS/CSS assets carry immutable Cache-Control and CSP header', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'Asset Cache Headers')).data;
    const t1 = await userA.api.submitTurn(conv.id, "Build a styled Vue page 'AssetCache'.");
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;
    await userA.api.publishSite(siteId, 1);

    const htmlRes = await userA.api.fetchStatic(`/sites/${userA.id}/${siteId}/`);
    const jsMatch = htmlRes.rawText.match(/(?:src|href)=["'](\.?\/?assets\/[^"']+\.js)["']/i);
    expect(jsMatch).toBeTruthy();
    const relJs = jsMatch![1].replace(/^\.\//, '');

    for (const url of [
      `/sites/${userA.id}/${siteId}/${relJs}`,
      `/sites-preview/${userA.id}/${siteId}/v1/${relJs}`,
    ]) {
      const res = await userA.api.fetchStatic(url);
      expect(res.status).toBe(200);
      const cc = (res.headers.get('cache-control') ?? '').toLowerCase();
      expect(cc).toContain('public');
      expect(cc).toContain('max-age=31536000');
      expect(cc).toContain('immutable');
      const csp = (res.headers.get('content-security-policy') ?? '').toLowerCase();
      expect(csp).toContain("connect-src 'none'");
    }
  });

  test('@tier1 nginx: hash-router published app loads and navigates cleanly inside and outside iframe', async ({
    userA,
    page,
    context,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'HashRouter Load')).data;
    const t1 = await userA.api.submitTurn(
      conv.id,
      "Build a Vue 3 hash-router app 'RouterDemo-1' using createWebHashHistory with two routes: Home ('#/' showing 'HOME_VIEW') and About ('#/about' showing 'ABOUT_VIEW'), and visible navigation links for Home and About.",
    );
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });

    const siteId = extractSiteId((await userA.api.getConversation(conv.id)).data, conv)!;
    await userA.api.publishSite(siteId, 1);

    await context.addCookies([
      {
        name: 'access_token',
        value: userA.api.cookies.get('access_token') ?? userA.token,
        url: env.baseUrl,
        httpOnly: true,
        sameSite: 'Lax',
      },
    ]);

    const watchers = attachErrorWatchers(page);
    const badStatusAssets: Array<{ url: string; status: number }> = [];
    page.on('response', (res) => {
      if (res.status() >= 400) {
        badStatusAssets.push({ url: res.url(), status: res.status() });
      }
    });

    // 1. Standalone published app load & #/about hash navigation
    const publishedPath = `/sites/${userA.id}/${siteId}/`;
    await page.goto(`${env.baseUrl}${publishedPath}`, {
      waitUntil: 'networkidle',
    });
    const appText = (await page.locator('#app').innerText()).trim();
    expect(appText.length).toBeGreaterThan(0);

    const standaloneAboutLink = page
      .getByRole('link', { name: /About/i })
      .or(page.locator('a[href*="#/about"]'))
      .or(page.getByText(/About/i));
    await expect(standaloneAboutLink.first()).toBeVisible({ timeout: 10_000 });
    await standaloneAboutLink.first().click();
    await expect.poll(() => page.url()).toContain('#/about');
    await expect(page.locator('#app')).not.toBeEmpty();

    // 2. Embedded inside same-origin <iframe> (verifies frame-ancestors 'self' + relative ./assets/)
    await page.goto(`${env.baseUrl}/`, { waitUntil: 'domcontentloaded' });
    await page.evaluate((src) => {
      const iframe = document.createElement('iframe');
      iframe.id = 'e2e-hash-router-iframe';
      iframe.src = src;
      iframe.style.width = '1024px';
      iframe.style.height = '768px';
      document.body.appendChild(iframe);
    }, publishedPath);

    const frame = page.frameLocator('#e2e-hash-router-iframe');
    await expect(frame.locator('#app')).not.toBeEmpty({ timeout: 20_000 });
    const iframeAboutLink = frame
      .getByRole('link', { name: /About/i })
      .or(frame.locator('a[href*="#/about"]'))
      .or(frame.getByText(/About/i));
    await expect(iframeAboutLink.first()).toBeVisible({ timeout: 10_000 });
    await iframeAboutLink.first().click();
    await expect
      .poll(() =>
        frame
          .locator('body')
          .evaluate((el) => el.ownerDocument.defaultView?.location.hash ?? ''),
      )
      .toContain('#/about');
    await expect(frame.locator('#app')).not.toBeEmpty();

    expect(watchers.pageErrors).toHaveLength(0);
    expect(badStatusAssets).toHaveLength(0);
  });
});
