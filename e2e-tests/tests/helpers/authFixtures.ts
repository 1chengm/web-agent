import { test as base, expect, type BrowserContext, type Page } from '@playwright/test';
import { ApiClient } from './apiClient.ts';
import { env, uniqueUsername } from './env.ts';
import { LOGIN_BTN_PATTERN, uiLogin } from './uiHelpers.ts';

export interface TestUser {
  id: number;
  username: string;
  password: string;
  token: string;
  api: ApiClient;
}

export async function createIsolatedUser(label = 'user'): Promise<TestUser> {
  const username = uniqueUsername(label);
  const password = env.defaultPassword;
  const api = new ApiClient(env.baseUrl, env.backendUrl);

  const regRes = await api.register(username, password);
  if (regRes.status !== 200 && regRes.status !== 201) {
    throw new Error(
      `Failed to register test user "${username}": HTTP ${regRes.status} ${regRes.rawText}`,
    );
  }

  const loginRes = await api.login(username, password);
  if (loginRes.status !== 200 || !loginRes.data?.token || !loginRes.data?.user?.id) {
    throw new Error(
      `Failed to login test user "${username}": HTTP ${loginRes.status} ${loginRes.rawText}`,
    );
  }

  return {
    id: loginRes.data.user.id,
    username,
    password,
    token: loginRes.data.token,
    api,
  };
}

export async function injectUserAuthIntoContext(
  context: BrowserContext,
  user: TestUser,
): Promise<void> {
  const cookieVal = user.api.cookies.get('access_token') ?? user.token;
  await context.addCookies([
    {
      name: 'access_token',
      value: cookieVal,
      url: env.baseUrl,
      httpOnly: true,
      sameSite: 'Lax',
    },
  ]);
}

export interface AuthFixtures {
  userA: TestUser;
  userB: TestUser;
  authedPage: Page;
  secondUserContext: {
    context: BrowserContext;
    page: Page;
    user: TestUser;
  };
  createUser: (label?: string) => Promise<TestUser>;
}

async function ensureInteractiveLoginIfPrompted(page: Page, user: TestUser): Promise<void> {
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
    const loginRes = await uiLogin(page, user.username, user.password);
    expect(loginRes.status()).toBe(200);
    await composerReady.first().waitFor({ state: 'visible', timeout: 10_000 });
  }
}

export const test = base.extend<AuthFixtures>({
  createUser: async ({}, use) => {
    await use((label?: string) => createIsolatedUser(label));
  },

  userA: async ({}, use) => {
    const user = await createIsolatedUser('userA');
    await use(user);
  },

  userB: async ({}, use) => {
    const user = await createIsolatedUser('userB');
    await use(user);
  },

  authedPage: async ({ page, context, userA }, use) => {
    await injectUserAuthIntoContext(context, userA);
    await page.goto(env.baseUrl, { waitUntil: 'domcontentloaded' });
    // If frontend routes to login because it expects an interactive login/token hydrate, sign in via UI
    await ensureInteractiveLoginIfPrompted(page, userA);
    await use(page);
  },

  secondUserContext: async ({ browser, userB }, use) => {
    const context = await browser.newContext();
    await injectUserAuthIntoContext(context, userB);
    const page = await context.newPage();
    await page.goto(env.baseUrl, { waitUntil: 'domcontentloaded' });
    await ensureInteractiveLoginIfPrompted(page, userB);
    await use({ context, page, user: userB });
    await context.close();
  },
});

export { expect };
