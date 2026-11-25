import { expect, test } from '../helpers/authFixtures.ts';
import { env, uniqueUsername } from '../helpers/env.ts';
import {
  assertCodeViewerReadOnly,
  attachErrorWatchers,
  clickVersionCard,
  forkCurrentConversation,
  getComposerInput,
  getPreviewIframe,
  getPreviewIframeLocator,
  openCodeTab,
  openPreviewTab,
  publishCurrentSite,
  readCodeViewerText,
  rollbackSiteToVersion,
  selectCodeFile,
  sendPrompt,
  startNewConversation,
  uiRegister,
  waitForTurnComplete,
} from '../helpers/uiHelpers.ts';

test.describe('@tier4 Scenario 1: Flagship Full Lifecycle Journey', () => {
  test('@tier4 Scenario 1: Register/Login -> chat -> fork to web_app -> build v1 & v2 -> Code tab -> Publish -> Rollback v1 -> CSP & cross-user 401', async ({
    page,
    context,
    browser,
    userB,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 3);
    const watchers = attachErrorWatchers(page);

    // 1. Register & verify HttpOnly access_token cookie
    const username = uniqueUsername('s1');
    const password = env.defaultPassword;
    const regRes = await uiRegister(page, username, password);
    expect([200, 201]).toContain(regRes.status());
    await expect(await getComposerInput(page)).toBeVisible({ timeout: 10_000 });

    const cookies = await context.cookies();
    const authCookie = cookies.find((c) => c.name === 'access_token');
    expect(authCookie).toBeTruthy();
    expect(authCookie!.httpOnly).toBe(true);

    // 2. Chat mode: WebAppCanvas is hidden; discuss cafe brand
    await startNewConversation(page, 'chat');
    await expect(getPreviewIframeLocator(page)).toHaveCount(0);

    await sendPrompt(
      page,
      'Let us design a boutique cafe website named "VELVET BEAN CAFE" featuring signature menu items "Espresso Tonic" and "Yuzu Croissant". Summarize briefly.',
    );
    await waitForTurnComplete(page, 60_000);

    // 3. Fork to web_app
    await forkCurrentConversation(page);

    // 4. Build v1 inside forked web_app conversation
    await sendPrompt(page, 'Build this website now without asking further questions.');
    await waitForTurnComplete(page, env.buildTimeoutMs);

    const frameV1 = await getPreviewIframe(page, env.buildTimeoutMs);
    const iframeLocator = getPreviewIframeLocator(page);
    const v1Src = (await iframeLocator.getAttribute('src')) ?? '';
    const urlMatch = v1Src.match(/\/sites-preview\/(\d+)\/(\d+)\/v1\//);
    expect(urlMatch).toBeTruthy();
    const uid = urlMatch![1];
    const siteId = urlMatch![2];

    // 5. Inspect v1 rendered content inside iframe
    await expect(frameV1.locator('body')).toContainText(/VELVET BEAN/i, { timeout: 20_000 });

    // 6. Iterate to v2
    await sendPrompt(
      page,
      'Upgrade to v2: add a bold banner "SEASONAL MENU V2" and an interactive category filter button.',
    );
    await waitForTurnComplete(page, env.buildTimeoutMs);

    await expect(iframeLocator).toHaveAttribute(
      'src',
      new RegExp(`/sites-preview/${uid}/${siteId}/v2/`),
      { timeout: env.buildTimeoutMs },
    );
    const frameV2 = await getPreviewIframe(page, env.buildTimeoutMs);
    await expect(frameV2.locator('body')).toContainText(/SEASONAL MENU V2/i, { timeout: 20_000 });

    // 7. Click historical v1 card -> iframe switches to v1; click v2 card -> back to v2
    await clickVersionCard(page, 1);
    const switchedV1 = await getPreviewIframe(page);
    await expect(switchedV1.locator('body')).not.toContainText(/SEASONAL MENU V2/i);

    await clickVersionCard(page, 2);
    const switchedV2 = await getPreviewIframe(page);
    await expect(switchedV2.locator('body')).toContainText(/SEASONAL MENU V2/i);

    // 8. Code tab: file tree & read-only source
    await openCodeTab(page);
    await selectCodeFile(page, 'package.json');
    const pkgText = await readCodeViewerText(page);
    expect(pkgText).toContain('vue');
    await assertCodeViewerReadOnly(page);

    // 9. Switch back to Preview, Publish v2, verify live URL & CSP headers
    await openPreviewTab(page);
    await publishCurrentSite(page);

    const liveUrl = `${env.baseUrl}/sites/${uid}/${siteId}/`;
    const liveTab = await context.newPage();
    const liveNavRes = await liveTab.goto(liveUrl, { waitUntil: 'networkidle' });
    expect(liveNavRes?.status()).toBe(200);
    const cspHeader = (liveNavRes?.headers()['content-security-policy'] ?? '').toLowerCase();
    expect(cspHeader).toContain("connect-src 'none'");
    await expect(liveTab.locator('body')).toContainText(/SEASONAL MENU V2/i);

    // 10. Rollback to v1 & verify live site switches to v1 while v2 preview stays intact
    await rollbackSiteToVersion(page, 1);
    await liveTab.reload({ waitUntil: 'networkidle' });
    await expect(liveTab.locator('body')).not.toContainText(/SEASONAL MENU V2/i);
    await expect(liveTab.locator('body')).toContainText(/VELVET BEAN/i);
    await liveTab.close();

    const previewV2Res = await context.request.get(
      `${env.baseUrl}/sites-preview/${uid}/${siteId}/v2/`,
    );
    expect(previewV2Res.status()).toBe(200);

    // 11. Cross-user User B & unauthenticated blocked with 401
    const anonContext = await browser.newContext();
    const anonLive = await anonContext.request.get(liveUrl, { maxRedirects: 0 });
    expect(anonLive.status()).toBe(401);
    await anonContext.close();

    const ctxB = await browser.newContext();
    await ctxB.addCookies([
      {
        name: 'access_token',
        value: userB.api.cookies.get('access_token') ?? userB.token,
        url: env.baseUrl,
        httpOnly: true,
        sameSite: 'Lax',
      },
    ]);
    const pageB = await ctxB.newPage();
    const resBLive = await pageB.goto(liveUrl);
    expect(resBLive?.status()).toBe(401);
    const resBPreview = await pageB.goto(
      `${env.baseUrl}/sites-preview/${uid}/${siteId}/v1/`,
    );
    expect(resBPreview?.status()).toBe(401);
    await ctxB.close();

    expect(watchers.pageErrors).toHaveLength(0);
    expect(watchers.failedResponses).toHaveLength(0);
  });
});
