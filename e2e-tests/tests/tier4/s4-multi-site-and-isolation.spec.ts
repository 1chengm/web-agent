import { expect, test } from '../helpers/authFixtures.ts';
import { env } from '../helpers/env.ts';
import {
  attachErrorWatchers,
  getPreviewIframe,
  getPreviewIframeLocator,
  publishCurrentSite,
  selectSidebarConversation,
  sendPrompt,
  startNewConversation,
  waitForTurnComplete,
} from '../helpers/uiHelpers.ts';

test.describe('@tier4 Scenario 4: Multi-Site Isolation & Cross-User Security Boundary', () => {
  test('@tier4 Scenario 4: Multi-site isolation (2 independent web_app sites by User A) and User B cross-user attack surface blocked', async ({
    authedPage,
    context,
    secondUserContext,
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2.5);
    const watchers = attachErrorWatchers(authedPage);

    // 1. User A builds & publishes Site 1
    await startNewConversation(authedPage, 'web_app');
    await sendPrompt(authedPage, "SITE-ONE-OCEAN: Build a Vue site with large title 'SITE-ONE-OCEAN'.");
    await waitForTurnComplete(authedPage, env.buildTimeoutMs);
    const frame1 = await getPreviewIframe(authedPage, env.buildTimeoutMs);
    await expect(frame1.locator('body')).toContainText(/SITE-ONE-OCEAN/i);

    const src1 = (await getPreviewIframeLocator(authedPage).getAttribute('src')) ?? '';
    const siteId1 = src1.match(/\/sites-preview\/\d+\/(\d+)\//)?.[1] ?? '';
    expect(Number(siteId1)).toBeGreaterThan(0);
    await publishCurrentSite(authedPage);

    // 2. User A builds & publishes Site 2 in a second web_app conversation
    await startNewConversation(authedPage, 'web_app');
    await sendPrompt(authedPage, "SITE-TWO-MOUNTAIN: Build a Vue site with large title 'SITE-TWO-MOUNTAIN'.");
    await waitForTurnComplete(authedPage, env.buildTimeoutMs);
    const frame2 = await getPreviewIframe(authedPage, env.buildTimeoutMs);
    await expect(frame2.locator('body')).toContainText(/SITE-TWO-MOUNTAIN/i);

    const src2 = (await getPreviewIframeLocator(authedPage).getAttribute('src')) ?? '';
    const siteId2 = src2.match(/\/sites-preview\/\d+\/(\d+)\//)?.[1] ?? '';
    expect(Number(siteId2)).toBeGreaterThan(0);
    expect(siteId2).not.toBe(siteId1);
    await publishCurrentSite(authedPage);

    // 3. Verify Site 1 remains untouched by Site 2
    await selectSidebarConversation(authedPage, /SITE-ONE-OCEAN/i);
    const switchedFrame1 = await getPreviewIframe(authedPage, 20_000);
    await expect(switchedFrame1.locator('body')).toContainText(/SITE-ONE-OCEAN/i);
    await expect(switchedFrame1.locator('body')).not.toContainText(/SITE-TWO-MOUNTAIN/i);

    const live1 = await context.request.get(`${env.baseUrl}/sites/${userA.id}/${siteId1}/`);
    expect(live1.status()).toBe(200);
    const live2 = await context.request.get(`${env.baseUrl}/sites/${userA.id}/${siteId2}/`);
    expect(live2.status()).toBe(200);

    // 4. User B in isolated second browser context is blocked from all User A resources
    const { context: ctxB, page: pageB } = secondUserContext;
    const navB1 = await pageB.goto(`${env.baseUrl}/sites/${userA.id}/${siteId1}/`);
    expect(navB1?.status()).toBe(401);

    const navB2 = await pageB.goto(`${env.baseUrl}/sites-preview/${userA.id}/${siteId1}/v1/`);
    expect(navB2?.status()).toBe(401);

    const apiChecks = [
      await ctxB.request.get(`${env.baseUrl}/api/sites/${siteId1}`),
      await ctxB.request.get(`${env.baseUrl}/api/sites/${siteId1}/files?version=1`),
      await ctxB.request.post(`${env.baseUrl}/api/sites/${siteId1}/publish`),
      await ctxB.request.post(`${env.baseUrl}/api/sites/${siteId1}/rollback`, {
        data: { version: 1 },
      }),
    ];
    for (const res of apiChecks) {
      expect([401, 403, 404]).toContain(res.status());
    }

    const userBSites = await (await ctxB.request.get(`${env.baseUrl}/api/sites`)).text();
    expect(userBSites).not.toContain('SITE-ONE-OCEAN');
    expect(userBSites).not.toContain('SITE-TWO-MOUNTAIN');

    expect(watchers.pageErrors).toHaveLength(0);
    expect(watchers.failedResponses).toHaveLength(0);
  });
});
