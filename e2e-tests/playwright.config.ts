import 'dotenv/config';
import { defineConfig, devices } from '@playwright/test';
import { env } from './tests/helpers/env.ts';

function resolveTierGrep(tier: typeof env.tier): RegExp | undefined {
  if (tier === 'all') return undefined;
  return new RegExp(`@${tier}\\b`);
}

export default defineConfig({
  testDir: './tests',
  fullyParallel: false,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 1 : 0,
  workers: env.workers,
  timeout: env.buildTimeoutMs,
  grep: resolveTierGrep(env.tier),
  expect: {
    timeout: 15_000,
  },
  reporter: [
    ['list'],
    ['html', { open: 'never', outputFolder: 'playwright-report' }],
  ],
  use: {
    baseURL: env.baseUrl,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    video: 'retain-on-failure',
    actionTimeout: 15_000,
    navigationTimeout: 30_000,
  },
  projects: [
    {
      name: 'chromium',
      use: {
        ...devices['Desktop Chrome'],
        ...(env.browserChannel ? { channel: env.browserChannel } : {}),
      },
    },
  ],
});
