import { exec } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { promisify } from 'node:util';

const execAsync = promisify(exec);

export type TierFilter = 'tier1' | 'tier2' | 'tier3' | 'tier4' | 'all';

function stripTrailingSlash(url: string): string {
  return url.replace(/\/+$/, '');
}

function resolveBackendUrl(): string | undefined {
  const raw =
    process.env.BACKEND_URL !== undefined
      ? process.env.BACKEND_URL
      : process.env.BACKEND_BASE_URL;
  if (raw === undefined) {
    return 'http://127.0.0.1:8080';
  }
  const trimmed = raw.trim();
  if (trimmed === '') {
    return undefined;
  }
  return stripTrailingSlash(trimmed);
}

function resolveTier(raw?: string): TierFilter {
  const normalized = (raw ?? 'all').trim().toLowerCase();
  if (
    normalized === 'tier1' ||
    normalized === 'tier2' ||
    normalized === 'tier3' ||
    normalized === 'tier4'
  ) {
    return normalized;
  }
  return 'all';
}

function parsePositiveInt(raw: string | undefined, fallback: number): number {
  if (!raw || raw.trim() === '') return fallback;
  const n = Number(raw);
  return Number.isFinite(n) && n > 0 ? n : fallback;
}

export interface E2EEnv {
  baseUrl: string;
  backendUrl: string | undefined;
  tier: TierFilter;
  buildTimeoutMs: number;
  turnSubmitMaxMs: number;
  codeReadMaxMs: number;
  fastMode: boolean;
  workers: number;
  runPrefix: string;
  defaultPassword: string;
  browserChannel: string | undefined;
  backendRestartCmd: string | undefined;
  dockerCheckCmd: string | undefined;
}

export const env: E2EEnv = {
  baseUrl: stripTrailingSlash(process.env.BASE_URL?.trim() || 'http://127.0.0.1'),
  backendUrl: resolveBackendUrl(),
  tier: resolveTier(process.env.E2E_TIER),
  buildTimeoutMs: parsePositiveInt(process.env.E2E_BUILD_TIMEOUT_MS, 360_000),
  turnSubmitMaxMs: parsePositiveInt(process.env.E2E_TURN_SUBMIT_MAX_MS, 100),
  codeReadMaxMs: parsePositiveInt(process.env.E2E_CODE_READ_MAX_MS, 50),
  fastMode: process.env.E2E_FAST_MODE === 'true',
  workers: parsePositiveInt(process.env.E2E_WORKERS, 1),
  runPrefix: (process.env.E2E_RUN_PREFIX?.trim() || 'e2e').replace(/[^a-zA-Z0-9_-]/g, ''),
  defaultPassword: process.env.E2E_TEST_PASSWORD?.trim() || 'E2eTestPass!2026',
  browserChannel: process.env.E2E_BROWSER_CHANNEL?.trim() || undefined,
  backendRestartCmd: process.env.BACKEND_RESTART_CMD?.trim() || undefined,
  dockerCheckCmd:
    (process.env.DOCKER_CHECK_CMD ?? process.env.DOCKER_PS_CMD)?.trim() || undefined,
};

export function uniqueUsername(label = 'user'): string {
  const safeLabel = label.replace(/[^a-zA-Z0-9_]/g, '').slice(0, 16) || 'user';
  const rand = randomBytes(3).toString('hex');
  return `${env.runPrefix}_${safeLabel}_${Date.now()}_${rand}`;
}

export interface HookResult {
  executed: boolean;
  stdout: string;
  stderr: string;
  exitCode: number;
}

export async function runOptionalHook(cmd?: string): Promise<HookResult> {
  if (!cmd || cmd.trim() === '') {
    return { executed: false, stdout: '', stderr: '', exitCode: 0 };
  }
  try {
    const { stdout, stderr } = await execAsync(cmd, { timeout: 120_000 });
    return {
      executed: true,
      stdout: stdout.trim(),
      stderr: stderr.trim(),
      exitCode: 0,
    };
  } catch (err: unknown) {
    const e = err as { stdout?: string; stderr?: string; code?: number };
    return {
      executed: true,
      stdout: (e.stdout ?? '').toString().trim(),
      stderr: (e.stderr ?? '').toString().trim(),
      exitCode: typeof e.code === 'number' ? e.code : 1,
    };
  }
}

export function parseContainerIds(stdout: string): string[] {
  return stdout
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => line.length > 0);
}

export async function waitForHealthy(
  targetUrl = env.baseUrl,
  timeoutMs = 60_000,
): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  const probeUrl = `${stripTrailingSlash(targetUrl)}/api/auth/me`;
  let lastError: unknown;

  while (Date.now() < deadline) {
    try {
      const res = await fetch(probeUrl, {
        method: 'GET',
        redirect: 'manual',
        signal: AbortSignal.timeout(3_000),
      });
      if (res.status > 0 && res.status < 500) {
        return;
      }
      lastError = new Error(`Health probe returned HTTP ${res.status}`);
    } catch (err) {
      lastError = err;
    }
    await new Promise((resolve) => setTimeout(resolve, 1_000));
  }
  throw new Error(
    `Service at ${probeUrl} did not become healthy within ${timeoutMs}ms: ${String(lastError)}`,
  );
}
