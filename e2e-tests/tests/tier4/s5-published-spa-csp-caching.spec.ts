import { expect, test } from '../helpers/authFixtures.ts';
import { env } from '../helpers/env.ts';
import {
  attachErrorWatchers,
  getPreviewIframe,
  getPreviewIframeLocator,
  publishCurrentSite,
  sendPrompt,
  startNewConversation,
  waitForTurnComplete,
} from '../helpers/uiHelpers.ts';

test.describe('@tier4 Scenario 5: Production-Like Published SPA, Caching & CSP Enforcement', () => {
  test('@tier4 Scenario 5: Multi-view Vue hash-router published app behavior in iframe & standalone tab, Nginx caching, 404 assets, and CSP enforcement', async ({
    authedPage,
    context,
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2);
    const watchers = attachErrorWatchers(authedPage);

    // 1. Build multi-page Vue hash-router app v1
    await startNewConversation(authedPage, 'web_app');
    await sendPrompt(
      authedPage,
      "Build a multi-page Vue Router (createWebHashHistory) travel guide app 'ATLAS GUIDE' with navigation links Home (#/) and Destinations (#/destinations).",
    );
    await waitForTurnComplete(authedPage, env.buildTimeoutMs);

    // 2. Iterate to v2
    await sendPrompt(
      authedPage,
      "Add a 'Saved Trips' counter button interaction on the Destinations view.",
    );
    await waitForTurnComplete(authedPage, env.buildTimeoutMs);

    const iframeLoc = getPreviewIframeLocator(authedPage);
    await expect(iframeLoc).toHaveAttribute('src', /\/v2\//, { timeout: env.buildTimeoutMs });
    const siteId = ((await iframeLoc.getAttribute('src')) ?? '').match(
      /\/sites-preview\/\d+\/(\d+)\//,
    )?.[1];
    expect(Number(siteId)).toBeGreaterThan(0);

    // 3. Publish v2
    await publishCurrentSite(authedPage);

    // 4. Verify hash navigation inside iframe
    const frame = await getPreviewIframe(authedPage);
    const destLink = frame
      .getByRole('link', { name: /Destinations/i })
      .or(frame.getByText(/Destinations/i));
    await destLink.first().click();
    await expect(frame.locator('body')).toContainText(/Saved Trips|Destinations/i);

    // 5. Open standalone published URL & verify Cache-Control + CSP + immutable assets
    const liveUrl = `${env.baseUrl}/sites/${userA.id}/${siteId}/`;
    const standalone = await context.newPage();
    const standaloneWatchers = attachErrorWatchers(standalone);
    const assetHeaders: Array<{ url: string; status: number; cc: string }> = [];

    standalone.on('response', (res) => {
      if (res.url().includes('/assets/')) {
        assetHeaders.push({
          url: res.url(),
          status: res.status(),
          cc: (res.headers()['cache-control'] ?? '').toLowerCase(),
        });
      }
    });

    const docRes = await standalone.goto(liveUrl, { waitUntil: 'networkidle' });
    expect(docRes?.status()).toBe(200);
    const docCc = (docRes?.headers()['cache-control'] ?? '').toLowerCase();
    expect(docCc).toContain('no-cache');
    expect(docCc).toContain('no-store');
    const docCsp = (docRes?.headers()['content-security-policy'] ?? '').toLowerCase();
    expect(docCsp).toContain("connect-src 'none'");
    expect(docCsp).toContain("form-action 'none'");

    expect(assetHeaders.length).toBeGreaterThan(0);
    for (const asset of assetHeaders) {
      expect(asset.status).toBe(200);
      expect(asset.cc).toContain('public');
      expect(asset.cc).toContain('max-age=31536000');
      expect(asset.cc).toContain('immutable');
    }

    const standaloneDest = standalone
      .getByRole('link', { name: /Destinations/i })
      .or(standalone.getByText(/Destinations/i));
    await standaloneDest.first().click();
    await expect(standalone.locator('#app')).not.toBeEmpty();

    // 6. Missing asset returns 404 (not 200 HTML fallback)
    const missingAsset = await context.request.get(
      `${env.baseUrl}/sites/${userA.id}/${siteId}/assets/missing-chunk-999.js`,
    );
    expect(missingAsset.status()).toBe(404);

    // 7. CSP connect-src 'none' blocks fetch('/api/auth/me') inside published page
    const cspOutcome = await standalone.evaluate(async () => {
      let violatedDirective = '';
      const handler = (e: SecurityPolicyViolationEvent) => {
        violatedDirective = e.violatedDirective;
      };
      document.addEventListener('securitypolicyviolation', handler);
      let fetchBlocked = false;
      try {
        await fetch('/api/auth/me');
      } catch {
        fetchBlocked = true;
      }
      await new Promise((r) => setTimeout(r, 150));
      document.removeEventListener('securitypolicyviolation', handler);
      return { fetchBlocked, violatedDirective };
    });
    expect(cspOutcome.fetchBlocked).toBe(true);
    expect(cspOutcome.violatedDirective).toContain('connect-src');

    await standalone.close();
    expect(standaloneWatchers.pageErrors).toHaveLength(0);
    expect(watchers.pageErrors).toHaveLength(0);
    expect(watchers.failedResponses).toHaveLength(0);
  });
});
