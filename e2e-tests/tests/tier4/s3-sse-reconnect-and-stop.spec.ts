import { expect, test } from '../helpers/authFixtures.ts';
import { env } from '../helpers/env.ts';
import {
  STOP_BTN_PATTERN,
  attachErrorWatchers,
  clickStopTurn,
  getPreviewIframe,
  sendPrompt,
  startNewConversation,
  waitForTurnComplete,
} from '../helpers/uiHelpers.ts';

test.describe('@tier4 Scenario 3: Mid-Build SSE Reconnect & Stop/Retry Recovery', () => {
  test('@tier4 Scenario 3: Mid-build SSE reconnect/reload recovery and Stop button turn interruption + retry', async ({
    authedPage,
    context,
  }) => {
    test.setTimeout(env.buildTimeoutMs * 2);
    const watchers = attachErrorWatchers(authedPage);

    await startNewConversation(authedPage, 'web_app');
    await sendPrompt(
      authedPage,
      "Create a 3-section fitness studio landing page named 'IRON PULSE'.",
    );

    // Wait until streaming begins (Stop button visible)
    const stopBtn = authedPage.getByRole('button', { name: STOP_BTN_PATTERN }).first();
    await expect(stopBtn).toBeVisible({ timeout: 20_000 });

    // Force transient offline -> online cycle to trigger EventSource Last-Event-ID reconnect
    await context.setOffline(true);
    await new Promise((resolve) => setTimeout(resolve, 1_500));
    await context.setOffline(false);

    // Turn completes cleanly without losing the final artifact
    await waitForTurnComplete(authedPage, env.buildTimeoutMs);
    const frameV1 = await getPreviewIframe(authedPage, env.buildTimeoutMs);
    await expect(frameV1.locator('body')).toContainText(/IRON PULSE/i, { timeout: 20_000 });

    // Start a complex second turn and interrupt via Stop button
    await sendPrompt(
      authedPage,
      'Completely redesign the app with 5 complex interactive dashboard modules, workout calculators, and detailed animations.',
    );
    await expect(stopBtn).toBeVisible({ timeout: 20_000 });
    await clickStopTurn(authedPage);
    await waitForTurnComplete(authedPage, 20_000);

    // Immediately submit follow-up prompt (must not hit 409 uk_turn_active)
    await sendPrompt(
      authedPage,
      "Keep it simple: just add a prominent footer 'STOP-RECOVERED-OK' and rebuild.",
    );
    await waitForTurnComplete(authedPage, env.buildTimeoutMs);

    const frameV2 = await getPreviewIframe(authedPage, env.buildTimeoutMs);
    await expect(frameV2.locator('body')).toContainText(/STOP-RECOVERED-OK/i, {
      timeout: 20_000,
    });

    expect(watchers.pageErrors).toHaveLength(0);
    expect(watchers.failedResponses).toHaveLength(0);
  });
});
