# web-agent Opaque-Box E2E Test Suite (`e2e-tests/`)

Independent Playwright + TypeScript 4-tier E2E test suite for `web-agent` MVP (M0–M3).
All tests communicate exclusively through external HTTP, SSE, Nginx, and Chromium browser interfaces with zero imports from backend Java or frontend Vue internals.

## Directory Structure

- `tests/helpers/` — `env.ts`, `apiClient.ts`, `sseClient.ts`, `authFixtures.ts`, `uiHelpers.ts`
- `tests/tier1/` — 12 files, 67 `@tier1` feature coverage specs
- `tests/tier2/` — 12 files, 62 `@tier2` boundary, negative & security specs
- `tests/tier3/` — 6 files, 18 `@tier3` cross-feature pairwise specs
- `tests/tier4/` — 5 files, 5 `@tier4` real-world browser journey specs

## Installation (Windows / pnpm)

If your global registry points to legacy `http://registry.npm.taobao.org/`, specify the npmmirror HTTPS registry:

```powershell
cd d:\java_IdeaProjects\web-agent\e2e-tests
pnpm install --registry=https://registry.npmmirror.com
```

If Playwright Chromium (`chromium-1208`) is already cached in `%LOCALAPPDATA%\ms-playwright`, browser download can be skipped during install:

```powershell
$env:PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD="1"
pnpm install --registry=https://registry.npmmirror.com
```

## Offline Verification (No Live Server Required)

```powershell
pnpm run typecheck
pnpm run list
pnpm run test:tier1 -- --list
pnpm run test:tier2 -- --list
pnpm run test:tier3 -- --list
pnpm run test:tier4 -- --list
```

## Live Execution

Copy `.env.example` to `.env` and adjust values for your environment, or pass environment variables directly:

```powershell
$env:BASE_URL="http://127.0.0.1"
$env:BACKEND_URL="http://127.0.0.1:8080"
pnpm test
```

Run individual tiers:

```powershell
pnpm run test:tier1
pnpm run test:tier2
pnpm run test:tier3
pnpm run test:tier4
```

Or filter via `E2E_TIER`:

```powershell
$env:E2E_TIER="tier1"
pnpm test
```

## Key Environment Variables

| Variable | Default | Purpose |
|---|---|---|
| `BASE_URL` | `http://127.0.0.1` | Nginx entry URL for browser, REST, SSE, `/sites/`, `/sites-preview/` |
| `BACKEND_URL` | `http://127.0.0.1:8080` | Direct Spring Boot URL for `/internal/site-authz` protocol tests; set empty (`BACKEND_URL=`) to skip direct backend probes |
| `E2E_TIER` | `all` | Filter tests by `@tier1`..`@tier4` (`all` runs everything) |
| `E2E_BUILD_TIMEOUT_MS` | `360000` | Timeout (ms) for real LLM + Docker Vite build tests |
| `E2E_TURN_SUBMIT_MAX_MS` | `100` | Max allowed latency (ms) for `POST /api/chat/turns` |
| `E2E_CODE_READ_MAX_MS` | `50` | Max allowed latency (ms) for `GET /api/sites/{id}/file` |
| `E2E_WORKERS` | `1` | Parallel worker count (keep `1` unless multi-container capacity is scaled) |
| `E2E_BROWSER_CHANNEL` | *(unset)* | Optional `chrome` or `msedge` channel override |
| `DOCKER_CHECK_CMD` | *(unset)* | Optional shell command listing active builder containers (e.g., `docker ps -q --filter ancestor=webagent/builder:node20`) to verify zero-Docker `chat` and `SiteCodeReader` invariants |
| `BACKEND_RESTART_CMD` | *(unset)* | Optional shell command restarting the backend service to verify cross-restart PG/memory persistence |
