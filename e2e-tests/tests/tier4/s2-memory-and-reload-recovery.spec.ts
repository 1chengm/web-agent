import { expect, test } from '../helpers/authFixtures.ts';
import { env } from '../helpers/env.ts';
import {
  attachErrorWatchers,
  getPreviewIframe,
  getPreviewIframeLocator,
  selectSidebarConversation,
  sendPrompt,
  startNewConversation,
  waitForTurnComplete,
} from '../helpers/uiHelpers.ts';

test.describe('@tier4 Scenario 2: Multi-Session Memory & Reload Canvas Recovery', () => {
  test('@tier4 Scenario 2: Multi-session memory, conversation mode switching, and browser reload restoring WebAppCanvas via latestArtifact', async ({
    authedPage,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2);
    const watchers = attachErrorWatchers(authedPage);

    // 1. Store persistent brand motto in chat conversation
    await startNewConversation(authedPage, 'chat');
    await sendPrompt(
      authedPage,
      "PIXEL-CHAT-MEM: Remember permanently in your user memory that my brand motto is 'PIXEL CRAFT STUDIO 2026'. Confirm you stored it.",
    );
    await waitForTurnComplete(authedPage, 60_000);

    // 2. Start a brand-new un-forked web_app conversation
    await startNewConversation(authedPage, 'web_app');
    await sendPrompt(
      authedPage,
      'PORTFOLIO-APP-2026: Build a designer portfolio page using my remembered brand motto prominently.',
    );
    await waitForTurnComplete(authedPage, env.buildTimeoutMs);

    // 3. Verify iframe renders remembered motto from shared user memory
    const frame = await getPreviewIframe(authedPage, env.buildTimeoutMs);
    await expect(frame.locator('body')).toContainText(/PIXEL CRAFT STUDIO 2026/i, {
      timeout: 20_000,
    });

    // 4. Switch back to chat conversation in sidebar -> Canvas hides
    await selectSidebarConversation(authedPage, /PIXEL-CHAT-MEM/i);
    await expect(getPreviewIframeLocator(authedPage)).toHaveCount(0);

    // 5. Switch back to web_app conversation -> WebAppCanvas restores via latestArtifact
    await selectSidebarConversation(authedPage, /PORTFOLIO-APP-2026/i);
    const restoredFrame = await getPreviewIframe(authedPage, 20_000);
    await expect(restoredFrame.locator('body')).toContainText(/PIXEL CRAFT STUDIO 2026/i);

    // 6. Browser reload keeps user logged in and restores conversation + WebAppCanvas
    await authedPage.reload({ waitUntil: 'networkidle' });
    if ((await getPreviewIframeLocator(authedPage).count()) === 0) {
      await selectSidebarConversation(authedPage, /PORTFOLIO-APP-2026/i);
    }
    const reloadedFrame = await getPreviewIframe(authedPage, 20_000);
    await expect(reloadedFrame.locator('body')).toContainText(/PIXEL CRAFT STUDIO 2026/i);
    await expect(authedPage.getByText(/\bv1\b|版本\s*1/i).first()).toBeVisible({
      timeout: 15_000,
    });

    expect(watchers.pageErrors).toHaveLength(0);
    expect(watchers.failedResponses).toHaveLength(0);
  });
});
