import { expect, test } from '../helpers/authFixtures.ts';
import { env, uniqueUsername } from '../helpers/env.ts';
import {
  assertCodeViewerReadOnly,
  attachErrorWatchers,
  clickStopTurn,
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
  uiLogout,
  uiRegister,
  waitForTurnComplete,
} from '../helpers/uiHelpers.ts';

test.describe('@tier1 Area 12: Frontend Auth, Workspace, SSE UI & WebAppCanvas', () => {
  test('@tier1 ui: user can register, reload authenticated session, and logout via UI', async ({
    page,
    context,
  }) => {
    const username = uniqueUsername('uiauth');
    const password = env.defaultPassword;

    const regRes = await uiRegister(page, username, password);
    expect([200, 201]).toContain(regRes.status());

    const composer = await getComposerInput(page);
    await expect(composer).toBeVisible({ timeout: 10_000 });

    const cookies = await context.cookies();
    const accessCookie = cookies.find((c) => c.name === 'access_token');
    expect(accessCookie).toBeTruthy();
    expect(accessCookie!.httpOnly).toBe(true);

    await page.reload({ waitUntil: 'domcontentloaded' });
    await expect(await getComposerInput(page)).toBeVisible({ timeout: 15_000 });

    await uiLogout(page);
    await expect(page.getByRole('button', { name: /登录|Sign in|Login/i }).first()).toBeVisible({
      timeout: 15_000,
    });
  });

  test('@tier1 ui: chat mode renders centered full-width stream without WebAppCanvas and completes live SSE reply', async ({
    authedPage,
  }) => {
    const watchers = attachErrorWatchers(authedPage);

    await startNewConversation(authedPage, 'chat');
    await expect(getPreviewIframeLocator(authedPage)).toHaveCount(0);

    await sendPrompt(authedPage, 'Reply with the exact token UI_CHAT_OK.');
    await waitForTurnComplete(authedPage, 60_000);

    await expect(getPreviewIframeLocator(authedPage)).toHaveCount(0);
    await expect(authedPage.getByText(/UI_CHAT_OK/i).first()).toBeVisible({ timeout: 15_000 });
    expect(watchers.pageErrors).toHaveLength(0);
  });

  test('@tier1 ui: stop button interrupts active SSE generation in UI', async ({
    authedPage,
  }) => {
    await startNewConversation(authedPage, 'chat');
    await sendPrompt(
      authedPage,
      'Write a very detailed 1500-word essay on observational astronomy and telescopes.',
    );

    await clickStopTurn(authedPage);
    await waitForTurnComplete(authedPage, 20_000);

    await sendPrompt(authedPage, 'Reply with UI_AFTER_STOP.');
    await waitForTurnComplete(authedPage, 60_000);
    await expect(authedPage.getByText(/UI_AFTER_STOP/i).first()).toBeVisible({ timeout: 15_000 });
  });

  test('@tier1 ui: fork button derives web_app conversation from chat conversation', async ({
    authedPage,
  }) => {
    await startNewConversation(authedPage, 'chat');
    await sendPrompt(
      authedPage,
      'Let us plan a minimalist bookstore website called PaperLeaf-11. Acknowledge briefly.',
    );
    await waitForTurnComplete(authedPage, 60_000);

    const forkRes = await forkCurrentConversation(authedPage);
    const forked = (await forkRes.json()) as { mode?: string; data?: { mode?: string } };
    const mode = forked.mode ?? forked.data?.mode;
    expect(mode).toBe('web_app');

    // Mode switch or workspace indicates web_app mode is active
    await expect(authedPage.getByText(/构建应用|web_app|Web App/i).first()).toBeVisible({
      timeout: 15_000,
    });
  });

  test('@tier1 ui: web_app build auto-opens WebAppCanvas with live iframe preview and version card', async ({
    authedPage,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    await startNewConversation(authedPage, 'web_app');
    await sendPrompt(
      authedPage,
      "Build a clean coffee menu Vue app titled 'BeanCraft-77' with 3 drinks.",
    );
    await waitForTurnComplete(authedPage, env.buildTimeoutMs);

    const frame = await getPreviewIframe(authedPage, env.buildTimeoutMs);
    await expect(frame.locator('body')).not.toBeEmpty({ timeout: 20_000 });
    await expect(authedPage.getByText(/\bv1\b|版本\s*1/i).first()).toBeVisible({
      timeout: 15_000,
    });
  });

  test('@tier1 ui: WebAppCanvas Code tab reads source files and Publish/Rollback buttons work', async ({
    authedPage,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2);

    await startNewConversation(authedPage, 'web_app');
    await sendPrompt(authedPage, "Build a simple Vue page titled 'CanvasOps-V1'.");
    await waitForTurnComplete(authedPage, env.buildTimeoutMs);
    await getPreviewIframe(authedPage, env.buildTimeoutMs);

    await sendPrompt(authedPage, "Update the page title to 'CanvasOps-V2'.");
    await waitForTurnComplete(authedPage, env.buildTimeoutMs);
    const iframe = getPreviewIframeLocator(authedPage);
    await expect(iframe).toHaveAttribute('src', /\/v2\//, { timeout: env.buildTimeoutMs });

    await openCodeTab(authedPage);
    await selectCodeFile(authedPage, 'package.json');
    const codeText = await readCodeViewerText(authedPage);
    expect(codeText).toContain('vue');
    await assertCodeViewerReadOnly(authedPage);

    await openPreviewTab(authedPage);
    const pubRes = await publishCurrentSite(authedPage);
    const pubJson = (await pubRes.json()) as {
      publishUrl?: string;
      data?: { publishUrl?: string };
    };
    const publishUrl = pubJson.publishUrl ?? pubJson.data?.publishUrl ?? '';
    expect(publishUrl).toMatch(/\/sites\/\d+\/\d+\//);

    await clickVersionCard(authedPage, 1);

    const rbRes = await rollbackSiteToVersion(authedPage, 1);
    const rbJson = (await rbRes.json()) as {
      currentVersion?: number;
      data?: { currentVersion?: number };
    };
    expect(rbJson.currentVersion ?? rbJson.data?.currentVersion).toBe(1);
  });
});
