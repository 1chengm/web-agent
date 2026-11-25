import { expect, type FrameLocator, type Locator, type Page, type Response } from '@playwright/test';
import { env } from './env.ts';

export interface ErrorWatchers {
  consoleErrors: string[];
  pageErrors: string[];
  failedResponses: Array<{ url: string; status: number }>;
}

export function attachErrorWatchers(page: Page): ErrorWatchers {
  const watchers: ErrorWatchers = {
    consoleErrors: [],
    pageErrors: [],
    failedResponses: [],
  };

  page.on('console', (msg) => {
    if (msg.type() === 'error') {
      watchers.consoleErrors.push(msg.text());
    }
  });
  page.on('pageerror', (err) => {
    watchers.pageErrors.push(err.message || String(err));
  });
  page.on('response', (res) => {
    if (res.status() >= 500) {
      watchers.failedResponses.push({ url: res.url(), status: res.status() });
    }
  });

  return watchers;
}

export const STOP_BTN_PATTERN = /^(停止|停止生成|Stop|Stop generating|中断)$/i;
export const SEND_BTN_PATTERN = /^(发送|Send|提交|Submit)$/i;
export const PUBLISH_BTN_PATTERN = /^(发布|Publish|重新发布)(\s*v?\d+)?$/i;
export const LOGIN_BTN_PATTERN = /^(登录|Sign in|Log in|Login)$/i;

async function waitForVisible(locator: Locator, timeoutMs: number): Promise<boolean> {
  return locator
    .first()
    .waitFor({ state: 'visible', timeout: timeoutMs })
    .then(() => true)
    .catch(() => false);
}

async function fillFirstVisible(locators: Locator[], value: string): Promise<void> {
  const target = await pickPreferredLocator(locators, 10_000);
  await target.fill(value);
}

async function pickPreferredLocator(candidates: Locator[], timeoutMs = 10_000): Promise<Locator> {
  let combined = candidates[0].first();
  for (let i = 1; i < candidates.length; i += 1) {
    combined = combined.or(candidates[i].first());
  }
  await expect(combined.first()).toBeVisible({ timeout: timeoutMs });
  for (const candidate of candidates) {
    if (await candidate.first().isVisible().catch(() => false)) {
      return candidate.first();
    }
  }
  return candidates[0].first();
}

async function findInteractiveOutsideSidebar(
  page: Page,
  pattern: RegExp,
): Promise<Locator | null> {
  const scopes = [page.locator('main, [role="main"]'), page];
  const roles: Array<'button' | 'radio' | 'tab' | 'menuitem'> = [
    'button',
    'radio',
    'tab',
    'menuitem',
  ];
  for (const scope of scopes) {
    for (const role of roles) {
      const loc = scope.getByRole(role, { name: pattern });
      const count = await loc.count().catch(() => 0);
      for (let i = 0; i < count; i += 1) {
        const nth = loc.nth(i);
        if (!(await nth.isVisible().catch(() => false))) continue;
        const inSidebar = await nth
          .evaluate((el) => Boolean(el.closest('aside')))
          .catch(() => false);
        if (!inSidebar) return nth;
      }
    }
  }
  return null;
}

async function findUsernameInput(page: Page): Promise<Locator> {
  const candidates = [
    page.getByLabel(/用户名|账号|Username/i),
    page.getByPlaceholder(/用户名|账号|Username/i),
    page.locator('input[name="username"], input[autocomplete="username"], input[type="text"]'),
  ];
  return pickPreferredLocator(candidates, 10_000);
}

async function findPasswordInput(page: Page): Promise<Locator> {
  const candidates = [
    page.getByLabel(/密码|Password/i),
    page.getByPlaceholder(/密码|Password/i),
    page.locator('input[type="password"]'),
  ];
  return pickPreferredLocator(candidates, 10_000);
}

export async function navigateToRegister(page: Page): Promise<void> {
  await page.goto(env.baseUrl, { waitUntil: 'domcontentloaded' });
  const registerLink = page
    .getByRole('link', { name: /注册|Register|Sign up|Create account/i })
    .or(page.getByRole('button', { name: /去注册|注册账号|Register|Sign up|Create account/i }))
    .or(page.getByRole('tab', { name: /注册|Register|Sign up/i }));

  if (await waitForVisible(registerLink, 5_000)) {
    await registerLink.first().click();
    return;
  }
  await page.goto(`${env.baseUrl}/register`, { waitUntil: 'domcontentloaded' });
}

export async function uiRegister(
  page: Page,
  username: string,
  password: string,
): Promise<Response> {
  await navigateToRegister(page);

  await fillFirstVisible(
    [
      page.getByLabel(/用户名|账号|Username/i),
      page.getByPlaceholder(/用户名|账号|Username/i),
      page.locator('input[name="username"], input[type="text"]'),
    ],
    username,
  );
  await fillFirstVisible(
    [
      page.getByLabel(/^密码$|^Password$/i),
      page.getByPlaceholder(/请输入密码|密码|Password/i),
      page.locator('input[type="password"]'),
    ],
    password,
  );

  // If a confirm password input is visible, populate it too
  const passwordInputs = page.locator('input[type="password"]');
  if ((await passwordInputs.count()) > 1) {
    await passwordInputs.nth(1).fill(password);
  }

  const submitBtn = await pickPreferredLocator([
    page.locator('form button[type="submit"]'),
    page.locator('form').getByRole('button', { name: /注册|Register|Sign up|提交|Create/i }),
    page.getByRole('button', { name: /^(注册|Register|Sign up|提交|Create account)$/i }).last(),
  ]);
  const [regRes] = await Promise.all([
    page.waitForResponse(
      (res) => res.url().includes('/api/auth/register') && res.request().method() === 'POST',
    ),
    submitBtn.click(),
  ]);

  if (regRes.ok()) {
    // Wait for either the authenticated workspace composer or a login form/button to mount
    // (handles both async route redirect to /login and non-URL-changing login view switches).
    const loginBtn = page.getByRole('button', { name: LOGIN_BTN_PATTERN });
    const composerReady = page
      .locator('textarea')
      .or(page.getByPlaceholder(/输入|提问|描述|消息|Prompt|Message|Ask/i));

    await composerReady
      .or(loginBtn)
      .first()
      .waitFor({ state: 'visible', timeout: 10_000 })
      .catch(() => undefined);

    if (await loginBtn.first().isVisible().catch(() => false)) {
      const loginRes = await uiLogin(page, username, password);
      expect(loginRes.status()).toBe(200);
      await composerReady.first().waitFor({ state: 'visible', timeout: 10_000 });
    } else {
      await composerReady.first().waitFor({ state: 'visible', timeout: 10_000 });
    }
  }
  return regRes;
}

export async function uiLogin(
  page: Page,
  username: string,
  password: string,
): Promise<Response> {
  const userInput = await findUsernameInput(page);
  const passInput = await findPasswordInput(page);
  await userInput.fill(username);
  await passInput.fill(password);

  const submitBtn = await pickPreferredLocator([
    page.locator('form button[type="submit"]'),
    page.locator('form').getByRole('button', { name: /登录|Sign in|Login/i }),
    page.getByRole('button', { name: /^(登录|Sign in|Login)$/i }).last(),
  ]);
  const [loginRes] = await Promise.all([
    page.waitForResponse(
      (res) => res.url().includes('/api/auth/login') && res.request().method() === 'POST',
    ),
    submitBtn.click(),
  ]);
  return loginRes;
}

export async function uiLogout(page: Page): Promise<void> {
  const logoutBtn = page.getByRole('button', { name: /退出|登出|注销|Logout|Sign out/i });
  if (!(await waitForVisible(logoutBtn, 2_000))) {
    // Try opening user menu if logout is inside a dropdown
    const menuTrigger = page.getByRole('button', { name: /账号|用户|Menu|Profile|e2e_/i });
    if (await waitForVisible(menuTrigger, 1_500)) {
      await menuTrigger.first().click();
    }
  }
  await expect(logoutBtn.first()).toBeVisible({ timeout: 5_000 });
  await Promise.all([
    page
      .waitForResponse(
        (res) => res.url().includes('/api/auth/logout') && res.request().method() === 'POST',
      )
      .catch(() => undefined),
    logoutBtn.first().click(),
  ]);
}

export async function startNewConversation(
  page: Page,
  mode: 'chat' | 'web_app',
): Promise<void> {
  const newBtn = page.getByRole('button', { name: /新建对话|新对话|New Chat|New/i });
  if (await waitForVisible(newBtn, 3_000)) {
    await newBtn.first().click();
  }

  const modePattern =
    mode === 'web_app'
      ? /构建应用|Web\s*App|Build\s*App|web_app|应用模式/i
      : /^(对话|纯对话|Chat|chat|对话模式)$/i;

  if (mode === 'chat') {
    // Home / new-chat defaults to chat; click explicit chat mode control only if present
    const deadline = Date.now() + 1_500;
    while (Date.now() < deadline) {
      const chatControl = await findInteractiveOutsideSidebar(page, modePattern);
      if (chatControl) {
        await chatControl.click();
        return;
      }
      await new Promise((r) => setTimeout(r, 150));
    }
    await getComposerInput(page);
    await expect(getPreviewIframeLocator(page)).toHaveCount(0);
    return;
  }

  const deadline = Date.now() + 8_000;
  while (Date.now() < deadline) {
    const webAppControl = await findInteractiveOutsideSidebar(page, modePattern);
    if (webAppControl) {
      await webAppControl.click();
      return;
    }
    await new Promise((r) => setTimeout(r, 200));
  }
  throw new Error(`Could not find interactive mode control for "${mode}" outside sidebar`);
}

export async function forkCurrentConversation(page: Page): Promise<Response> {
  const forkBtn = page.getByRole('button', {
    name: /基于此对话构建应用|基于当前对话派生|派生|Fork/i,
  });
  const [forkRes] = await Promise.all([
    page.waitForResponse(
      (res) =>
        /\/api\/chat\/conversations\/\d+\/fork/.test(res.url()) &&
        res.request().method() === 'POST',
    ),
    forkBtn.first().click(),
  ]);
  expect(forkRes.status()).toBeLessThan(300);
  return forkRes;
}

export async function selectSidebarConversation(
  page: Page,
  titleOrSnippet: string | RegExp,
): Promise<void> {
  const sidebar = page.locator('aside, nav').first();
  const item = sidebar.getByText(titleOrSnippet).first();
  await expect(item).toBeVisible({ timeout: 10_000 });
  await item.click();
}

export async function getComposerInput(page: Page): Promise<Locator> {
  const textbox = page
    .getByRole('textbox')
    .or(page.getByPlaceholder(/输入|提问|描述|消息|Prompt|Message|Ask/i))
    .or(page.locator('textarea'));
  await expect(textbox.first()).toBeVisible({ timeout: 10_000 });
  return textbox.first();
}

export async function sendPrompt(
  page: Page,
  text: string,
): Promise<Response> {
  const composer = await getComposerInput(page);
  await composer.fill(text);

  const sendBtn = page.getByRole('button', { name: SEND_BTN_PATTERN });
  const turnPromise = page.waitForResponse(
    (res) => res.url().endsWith('/api/chat/turns') && res.request().method() === 'POST',
  );

  if (await waitForVisible(sendBtn, 1_500)) {
    await sendBtn.first().click();
  } else {
    await composer.press('Enter');
  }

  const res = await turnPromise;
  expect(res.status()).toBeLessThan(300);
  return res;
}

export async function waitForTurnComplete(
  page: Page,
  timeoutMs = env.buildTimeoutMs,
): Promise<void> {
  const stopBtn = page.getByRole('button', { name: STOP_BTN_PATTERN });
  const sendBtn = page.getByRole('button', { name: SEND_BTN_PATTERN });

  // Wait briefly for Stop button if Send button is visible (handles async Stop mount without
  // blocking long when a fast chat turn already completed before waitForTurnComplete ran).
  const stopVisibleNow = await stopBtn.first().isVisible().catch(() => false);
  const sendVisibleNow = await sendBtn.first().isVisible().catch(() => false);
  if (!stopVisibleNow && sendVisibleNow) {
    await waitForVisible(stopBtn, Math.min(1_000, timeoutMs));
  }

  await expect(stopBtn.first()).toBeHidden({ timeout: timeoutMs });
  await expect(sendBtn.first()).toBeVisible({ timeout: timeoutMs });

  const composer = await getComposerInput(page);
  await expect(composer).toBeEnabled({ timeout: timeoutMs });
}

export async function clickStopTurn(page: Page): Promise<Response> {
  const stopBtn = page.getByRole('button', { name: STOP_BTN_PATTERN });
  await expect(stopBtn.first()).toBeVisible({ timeout: 15_000 });
  const [stopRes] = await Promise.all([
    page.waitForResponse(
      (res) =>
        /\/api\/chat\/turns\/\d+\/stop/.test(res.url()) && res.request().method() === 'POST',
    ),
    stopBtn.first().click(),
  ]);
  expect(stopRes.status()).toBe(200);
  return stopRes;
}

export function getPreviewIframeLocator(page: Page): Locator {
  return page.locator('iframe[src*="/sites-preview/"]').first();
}

export async function getPreviewIframe(
  page: Page,
  timeoutMs = env.buildTimeoutMs,
): Promise<FrameLocator> {
  const iframe = getPreviewIframeLocator(page);
  await expect(iframe).toBeVisible({ timeout: timeoutMs });
  await expect(iframe).toHaveAttribute('src', /\/sites-preview\/\d+\/\d+\/v\d+\//, {
    timeout: timeoutMs,
  });
  return page.frameLocator('iframe[src*="/sites-preview/"]').first();
}

async function findVersionCardOutsideSidebar(
  page: Page,
  pattern: RegExp,
): Promise<Locator | null> {
  const scopes = [page.locator('main, [role="main"]'), page];
  for (const scope of scopes) {
    const buttons = scope.getByRole('button', { name: pattern });
    const count = await buttons.count().catch(() => 0);
    for (let i = 0; i < count; i += 1) {
      const nth = buttons.nth(i);
      if (!(await nth.isVisible().catch(() => false))) continue;
      const excluded = await nth
        .evaluate((el) => {
          if (el.closest('aside, header')) return true;
          const label = (el.getAttribute('aria-label') ?? el.textContent ?? '').trim();
          return /^(发布|Publish|重新发布)\b/i.test(label);
        })
        .catch(() => false);
      if (!excluded) return nth;
    }
  }
  return null;
}

export async function clickVersionCard(page: Page, version: number): Promise<void> {
  const pattern = new RegExp(`\\bv${version}\\b|版本\\s*${version}`, 'i');

  let target: Locator | null = null;
  const deadline = Date.now() + 15_000;
  while (Date.now() < deadline) {
    target = await findVersionCardOutsideSidebar(page, pattern);
    if (target) break;
    await new Promise((r) => setTimeout(r, 150));
  }

  if (!target) {
    const fallbackScope = (await page.locator('main, [role="main"]').count()) > 0
      ? page.locator('main, [role="main"]')
      : page;
    const textFallback = fallbackScope
      .locator('*:not(aside):not(aside *):not(header):not(header *)')
      .getByText(pattern)
      .first();
    await expect(textFallback).toBeVisible({ timeout: 5_000 });
    target = textFallback;
  }

  await target.click();

  const iframe = getPreviewIframeLocator(page);
  await expect(iframe).toHaveAttribute(
    'src',
    new RegExp(`/sites-preview/\\d+/\\d+/v${version}/`),
    { timeout: 15_000 },
  );
}

export async function openCodeTab(page: Page): Promise<void> {
  const codeTab = page
    .getByRole('tab', { name: /代码|Code/i })
    .or(page.getByRole('button', { name: /^(代码|Code)$/i }));
  await expect(codeTab.first()).toBeVisible({ timeout: 15_000 });
  await codeTab.first().click();
}

export async function openPreviewTab(page: Page): Promise<void> {
  const previewTab = page
    .getByRole('tab', { name: /预览|Preview/i })
    .or(page.getByRole('button', { name: /^(预览|Preview)$/i }));
  await expect(previewTab.first()).toBeVisible({ timeout: 15_000 });
  await previewTab.first().click();
}

export async function selectCodeFile(page: Page, filename: string): Promise<void> {
  const fileBtn = page
    .getByRole('button', { name: new RegExp(filename.replace('.', '\\.'), 'i') })
    .or(page.getByRole('treeitem', { name: new RegExp(filename.replace('.', '\\.'), 'i') }))
    .or(page.getByText(filename, { exact: false }));
  await expect(fileBtn.first()).toBeVisible({ timeout: 15_000 });
  await fileBtn.first().click();
}

export async function readCodeViewerText(page: Page): Promise<string> {
  const codeArea = page.locator('pre, code, textarea[readonly]').last();
  await expect(codeArea).toBeVisible({ timeout: 15_000 });
  const tagName = await codeArea.evaluate((el) => el.tagName.toLowerCase());
  if (tagName === 'textarea') {
    return (await codeArea.inputValue()).trim();
  }
  return (await codeArea.innerText()).trim();
}

export async function assertCodeViewerReadOnly(page: Page): Promise<void> {
  await expect(
    page.locator(
      'textarea[data-code-editor]:not([readonly]), [data-code-editor][contenteditable="true"]',
    ),
  ).toHaveCount(0);

  const codeArea = page.locator('pre, code, textarea[readonly]').last();
  await expect(codeArea).toBeVisible({ timeout: 15_000 });

  const isReadOnly = await codeArea.evaluate((el) => {
    if ((el as HTMLElement).isContentEditable) return false;
    if (el.tagName.toLowerCase() === 'textarea') {
      return (el as HTMLTextAreaElement).readOnly;
    }
    return el.querySelectorAll('textarea:not([readonly]), [contenteditable="true"]').length === 0;
  });
  expect(isReadOnly).toBe(true);

  const composer = await getComposerInput(page);
  const composerHandle = await composer.elementHandle();
  const editableOutsideComposer = await page
    .locator('textarea:not([readonly]), [contenteditable="true"]')
    .evaluateAll(
      (els, comp) => els.filter((el) => el !== comp).length,
      composerHandle,
    );
  expect(editableOutsideComposer).toBe(0);
}

export async function publishCurrentSite(page: Page): Promise<Response> {
  const publishBtn = page.getByRole('button', { name: PUBLISH_BTN_PATTERN });
  await expect(publishBtn.first()).toBeVisible({ timeout: 15_000 });
  const [res] = await Promise.all([
    page.waitForResponse(
      (r) => /\/api\/sites\/\d+\/publish/.test(r.url()) && r.request().method() === 'POST',
    ),
    publishBtn.first().click(),
  ]);
  expect(res.status()).toBe(200);
  return res;
}

export async function rollbackSiteToVersion(
  page: Page,
  version: number,
): Promise<Response> {
  const directRollbackBtn = page.getByRole('button', {
    name: new RegExp(`(回滚|Rollback).*v?${version}\\b`, 'i'),
  });
  const triggerRollbackBtn = page.getByRole('button', {
    name: /^(回滚|Rollback)$/i,
  });
  const fallbackRollbackBtn = page.getByRole('button', {
    name: /回滚|Rollback/i,
  });

  const rollbackTrigger = await pickPreferredLocator(
    [directRollbackBtn, triggerRollbackBtn, fallbackRollbackBtn],
    15_000,
  );

  let rollbackRes: Response | null = null;
  let resError: unknown = null;
  const resPromise = page
    .waitForResponse(
      (r) => /\/api\/sites\/\d+\/rollback/.test(r.url()) && r.request().method() === 'POST',
    )
    .then((res) => {
      rollbackRes = res;
      return res;
    })
    .catch((err) => {
      resError = err;
      return null;
    });

  await rollbackTrigger.click();

  // Support direct rollback, confirmation modal, and dropdown menu (<button> / menuitem / option)
  const confirmBtn = page
    .getByRole('button', { name: /确认回滚|确定|Confirm/i })
    .filter({ visible: true });
  const versionItemPattern = new RegExp(`^v${version}(?!\\d)`, 'i');
  const menuVersionBtn = page
    .locator(
      'header button, [role="menu"] button, [role="listbox"] button, [role="dialog"] button, [role="menuitem"], [role="option"]',
    )
    .filter({ hasText: versionItemPattern })
    .filter({ hasNotText: /^(发布|Publish|重新发布)/i })
    .filter({ visible: true });

  const raceWinner = await Promise.race([
    resPromise.then((res) => (res ? ('responded' as const) : ('error' as const))),
    waitForVisible(confirmBtn, 2_500).then((ok) => (ok ? ('confirm' as const) : null)),
    waitForVisible(menuVersionBtn, 2_500).then((ok) => (ok ? ('menu' as const) : null)),
  ]);

  if (!rollbackRes && raceWinner !== 'error') {
    if (raceWinner === 'confirm' || (await confirmBtn.first().isVisible().catch(() => false))) {
      const versionOption = page
        .getByRole('option', { name: new RegExp(`^v?${version}(?!\\d)`, 'i') })
        .filter({ visible: true })
        .or(menuVersionBtn);
      if (await versionOption.first().isVisible().catch(() => false)) {
        await versionOption.first().click();
      }
      await confirmBtn.first().click();
    } else if (
      raceWinner === 'menu' ||
      (await menuVersionBtn.first().isVisible().catch(() => false))
    ) {
      await menuVersionBtn.first().click();
    }
  }

  const res = rollbackRes ?? (await resPromise);
  if (!res) {
    throw resError instanceof Error
      ? resError
      : new Error(`Rollback POST response for v${version} was not received`);
  }
  expect(res.status()).toBe(200);
  return res;
}
