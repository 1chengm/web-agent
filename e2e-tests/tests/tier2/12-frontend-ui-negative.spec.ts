import { expect, test } from '../helpers/authFixtures.ts';
import { ApiClient } from '../helpers/apiClient.ts';
import { env } from '../helpers/env.ts';
import {
  SEND_BTN_PATTERN,
  getComposerInput,
  startNewConversation,
  uiLogin,
  uiRegister,
} from '../helpers/uiHelpers.ts';

test.describe('@tier2 Area 12: Frontend UI Negative & Boundary', () => {
  test('@tier2 ui-neg: login with wrong password displays error feedback and stays unauthenticated', async ({
    page,
    userA,
  }) => {
    await page.goto(env.baseUrl, { waitUntil: 'domcontentloaded' });
    const loginRes = await uiLogin(page, userA.username, 'WrongPass99!');
    expect(loginRes.status()).toBe(401);

    await expect(
      page
        .getByRole('alert')
        .or(page.getByText(/错误|失败|Invalid|Unauthorized|incorrect/i))
        .first(),
    ).toBeVisible({ timeout: 10_000 });

    const anonCheck = new ApiClient(env.baseUrl, env.backendUrl, 'none');
    expect((await anonCheck.me('none')).status).toBe(401);
  });

  test('@tier2 ui-neg: register with duplicate username shows conflict error', async ({
    page,
    userA,
  }) => {
    const regRes = await uiRegister(page, userA.username, 'ValidPass123!');
    expect(regRes.status()).toBe(409);

    await expect(
      page
        .getByRole('alert')
        .or(page.getByText(/已存在|重复|Conflict|already exists|taken/i))
        .first(),
    ).toBeVisible({ timeout: 10_000 });
  });

  test('@tier2 ui-neg: unauthenticated visit to protected route redirects to Login', async ({
    page,
  }) => {
    await page.goto(`${env.baseUrl}/`, { waitUntil: 'domcontentloaded' });
    await expect(page.getByRole('button', { name: /登录|Sign in|Login/i }).first()).toBeVisible({
      timeout: 15_000,
    });

    await page.goto(`${env.baseUrl}/workspace`, { waitUntil: 'domcontentloaded' });
    await expect(page.getByRole('button', { name: /登录|Sign in|Login/i }).first()).toBeVisible({
      timeout: 15_000,
    });
  });

  test('@tier2 ui-neg: future mode placeholders (PPT / DeepResearch) are disabled and cannot create turns', async ({
    authedPage,
  }) => {
    let forbiddenConvRequest = false;
    authedPage.on('request', (req) => {
      if (
        req.url().includes('/api/chat/conversations') &&
        req.method() === 'POST' &&
        /ppt|deep_research/i.test(req.postData() ?? '')
      ) {
        forbiddenConvRequest = true;
      }
    });

    const pptBtn = authedPage
      .getByRole('button', { name: /PPT/i })
      .or(authedPage.getByText(/PPT/i));
    const hasPptBtn = await pptBtn
      .first()
      .waitFor({ state: 'visible', timeout: 3_000 })
      .then(() => true)
      .catch(() => false);
    if (hasPptBtn) {
      const isDisabled =
        (await pptBtn.first().isDisabled().catch(() => false)) ||
        (await pptBtn.first().getAttribute('aria-disabled')) === 'true';
      if (!isDisabled) {
        await pptBtn.first().click({ force: true }).catch(() => undefined);
      }
    }

    const drBtn = authedPage
      .getByRole('button', { name: /深度研究|Deep\s*Research/i })
      .or(authedPage.getByText(/深度研究|Deep\s*Research/i));
    const hasDrBtn = await drBtn
      .first()
      .waitFor({ state: 'visible', timeout: 3_000 })
      .then(() => true)
      .catch(() => false);
    if (hasDrBtn) {
      const isDisabled =
        (await drBtn.first().isDisabled().catch(() => false)) ||
        (await drBtn.first().getAttribute('aria-disabled')) === 'true';
      if (!isDisabled) {
        await drBtn.first().click({ force: true }).catch(() => undefined);
      }
    }

    expect(forbiddenConvRequest).toBe(false);
  });

  test('@tier2 ui-neg: empty or whitespace-only composer submission is blocked in UI', async ({
    authedPage,
  }) => {
    await startNewConversation(authedPage, 'chat');

    let submittedTurn = false;
    authedPage.on('request', (req) => {
      if (req.url().endsWith('/api/chat/turns') && req.method() === 'POST') {
        submittedTurn = true;
      }
    });

    const composer = await getComposerInput(authedPage);
    await composer.fill('   ');
    await composer.press('Enter');

    const sendBtn = authedPage.getByRole('button', { name: SEND_BTN_PATTERN });
    const hasSendBtn = await sendBtn
      .first()
      .waitFor({ state: 'visible', timeout: 1_500 })
      .then(() => true)
      .catch(() => false);
    if (hasSendBtn) {
      const disabled = await sendBtn.first().isDisabled().catch(() => false);
      if (!disabled) {
        await sendBtn.first().click({ force: true }).catch(() => undefined);
      }
    }

    await new Promise((resolve) => setTimeout(resolve, 600));
    expect(submittedTurn).toBe(false);
  });
});
