# 跨源沙箱安全隔离与 Chat 交互式 UI 最小化改造实施计划

> **文档日期**：2026-12-26  
> **关联调研**：[安全防护、跨源隔离与 Chat 交互式 UI 架构调研](../性能优化/2026-12-26-sandbox-isolation-security-and-interactive-ui.md)  
> **目标版本**：`v0.10.6`  
> **技术栈**：Java 21 · Spring Boot 4.1.1 · AgentScope 2.0.5 · Vue 3.5 · Pinia 4 · Tailwind CSS v4 · Nginx 1.27

**Goal:** 一次性落地极简、高 ROI 的「独立无 Cookie 沙箱域（`sandbox.epsilon.beauty`，未来零代码切独立根域）全链路跨源安全隔离 + Task Vue 站点纯静态直出与统一 `postMessage` 点选 + Chat 模式路线 B 交互式卡片（双模沙箱 + 双向交互闭环 + 一键转 Task）」，并同步做减法清除历史同源/鉴权/补丁包袱。

**Architecture:**
1. **纯静态跨源沙箱域**：新增 `nginx-sandbox-ssl.conf.template` 与极简 `widget-proxy.html`，独立托管 Chat 双层沙箱代理壳（内层无 `allow-same-origin` 空源 + 严控 CSP）以及 Task 站点 `/sites/`、`/sites-preview/`（纯静态直出，零 `/_authz`、无 `/api/` 反代、携带 `Origin-Agent-Cluster: ?1` 与强 HTTP CSP）；主站 Nginx 仅负责 `/api/`、SSE 与主站 SPA，并补齐防点击劫持头。
2. **统一 `postMessage` 跨源点选与极简后端 URL 配置**：`WebAgentProperties.Site` 收敛为单一 `sandboxOrigin`（`WEBAGENT_SITE_SANDBOX_ORIGIN`）；`vite-plugin-wa-source-tagger.ts` 通过 `transformIndexHtml` 注入休眠式跨源点选探针；`previewInspector.ts` 统一走 `postMessage` 通道；`WebAppCanvas.vue` 固定附加 `sandbox="allow-scripts allow-same-origin allow-forms allow-downloads"`。
3. **Chat 模式路线 B 交互式卡片**：后端在 `ChatModeHandler` 仅对 Web Profile 挂载无状态 `RenderInteractiveWidgetTool`，复用现有 9 帧 SSE（`artifact_update` + `kind = inline_widget`）直接落库 `chat_message.blocks`（零建表）；前端 `widgetSandbox.ts` 统一构建沙箱文档，`InlineWidgetCard.vue` 按 `sandboxOrigin` 在跨源双层 Proxy 与本地空源 `srcdoc` 间自动切换，支持明暗主题同步、高度自适应、`sendPrompt` 追问闭环与一键升格 Task。

---

## 1. 改造与减法边界（极简、零历史包袱）

- **保留并落地的 4 大核心模块**：
  - **M1（Nginx 与部署）**：独立沙箱域静态模板、主站防点击劫持与剥离旧站点路由、运行时 `runtime-config.js`、极简 `widget-proxy.html`、Compose & `.env.example`；
  - **M2（后端极简化配置与 URL 拼装）**：`WebAgentProperties.Site` 单一 `sandboxOrigin`、`SitePathUtils` 统一拼装跨源预览/发布 URL、删除站点静态鉴权与预签名整条链路；
  - **M3（Task 站点统一跨源点选与沙箱加固）**：`vite-plugin-wa-source-tagger.ts` 注入 `postMessage` 探针、`previewInspector.ts` 纯 `postMessage` 实现、`WebAppCanvas.vue` 固定 `sandbox`、清理 `VueTemplateInitializer` 老补丁与 `PublishServiceImpl` 密钥正则；
  - **M4（Chat 路线 B 交互式卡片）**：`RenderInteractiveWidgetTool`、`ChatModeHandler` Web 专属挂载、`widgetSandbox.ts` 单源 HTML 构建、`InlineWidgetCard.vue` 渲染与双向闭环。
- **明确不做 / 已减法删除**：
  - 不建新表或 SQL 迁移（交互卡片直接落库既有 `chat_message.blocks` JSONB）；
  - 不做站点静态预签名与 `/_authz` 鉴权（删除 `SitePreviewSignUtils`、`SiteAuthzController`、`SiteAccessParam`、`nginx-sites-local.inc`、`nginx-sites-redirect.inc.template`、`docs/nginx-sites.conf` 及旧 `site-authz` E2E 用例）；
  - 不保留同源 DOM 检查双轨、老工作区补丁与后端 HTML/密钥正则黑名单。

---

## 2. 分模块任务清单

### Task 1（M1）：Nginx 独立沙箱域配置、极简 `widget-proxy.html` 与容器启动脚本

**Files:**
- Create: `frontend/public/widget-proxy.html`
- Create: `frontend/public/runtime-config.js`
- Create: `frontend/nginx-sandbox-ssl.conf.template`
- Delete: `docs/nginx-sites.conf`
- Modify: `frontend/nginx-app-locations.inc`
- Modify: `frontend/nginx-ssl.conf.template`
- Modify: `frontend/docker-entrypoint-ssl.sh`
- Modify: `frontend/Dockerfile`
- Modify: `frontend/index.html`
- Modify: `docker-compose.prod.yml`
- Modify: `deploy/.env.example`

**核心验收点：**
- [x] `widget-proxy.html` 精简为纯转发壳，校验 `parentOrigin` 与 `token` 后将父窗口构建好的安全 `srcdoc` 写入内层无 `allow-same-origin` 的 `<iframe sandbox="allow-scripts allow-forms">`，并双向转发 `theme` / `resize` / `send_prompt` / `copy`。
- [x] `nginx-sandbox-ssl.conf.template` 监听 `${SANDBOX_DOMAIN}` 80/443，纯静态直出 `/widget-proxy.html`、`/sites/` 与 `/sites-preview/`（严禁 `/api/` 反代与 `/_authz`）；全量响应带 `Origin-Agent-Cluster: ?1`、`X-Content-Type-Options: nosniff`、`Referrer-Policy: no-referrer` 与严格 HTTP CSP（`connect-src 'none'; form-action 'none'; object-src 'none'; img-src 'self' data: blob:; font-src 'self' data:; frame-ancestors ${MAIN_ORIGIN}`）。
- [x] 主站 `nginx-app-locations.inc` 仅保留 SSE、`/api/`、`/runtime-config.js`、`/widget-proxy.html -> 404` 与 SPA，并补充 `Origin-Agent-Cluster: ?1`、`X-Content-Type-Options: nosniff`、`X-Frame-Options: DENY` 及 `frame-ancestors 'none'`；容器启动脚本自动按 `SANDBOX_DOMAIN` 渲染 `sandbox-ssl.conf` 与 `runtime-config.js`。

---

### Task 2（M2）：后端站点配置收敛与静态鉴权/冗余校验清理

**Files:**
- Delete: `src/main/java/com/mcc/webagent/controller/SiteAuthzController.java`
- Delete: `src/main/java/com/mcc/webagent/model/param/SiteAccessParam.java`
- Delete: `src/test/java/com/mcc/webagent/controller/SiteAuthzControllerTest.java`
- Delete: `e2e-tests/tests/tier1/02-site-authz.spec.ts`
- Delete: `e2e-tests/tests/tier2/02-site-authz-security.spec.ts`
- Modify: `src/main/java/com/mcc/webagent/config/WebAgentProperties.java`
- Modify: `src/main/resources/application.yaml`
- Modify: `src/main/java/com/mcc/webagent/common/constant/HttpHeaderConstant.java`
- Modify: `src/main/java/com/mcc/webagent/common/constant/SiteConstant.java`
- Modify: `src/main/java/com/mcc/webagent/common/util/SitePathUtils.java`
- Modify: `src/main/java/com/mcc/webagent/service/SiteService.java`
- Modify: `src/main/java/com/mcc/webagent/service/impl/SiteServiceImpl.java`
- Modify: `src/main/java/com/mcc/webagent/controller/DevStaticSiteController.java`
- Modify: `src/main/java/com/mcc/webagent/agent/tool/StageWebPreviewTool.java`
- Modify: `src/main/java/com/mcc/webagent/service/impl/ConversationServiceImpl.java`
- Modify: `src/main/java/com/mcc/webagent/service/impl/PublishServiceImpl.java`
- Modify: `src/test/java/com/mcc/webagent/service/impl/SiteServiceImplTest.java`
- Modify: `src/test/java/com/mcc/webagent/service/impl/PublishServiceImplTest.java`
- Modify: `e2e-tests/tests/helpers/apiClient.ts`
- Modify: `e2e-tests/tests/tier3/auth-nginx-security.spec.ts`

**核心验收点：**
- [x] `WebAgentProperties.Site` 仅保留 `rootDir`、`sandboxOrigin`、`maxLocalVersions`、`maxFiles`、`maxTotalBytes`、`devStaticServing`；`SitePathUtils` 统一用 `resolveSandboxOrigin()` 拼装 `previewUrl` 与 `publishUrl`。
- [x] 彻底移除 `SiteAuthzController`、`SiteAccessParam`、`SiteService#authorizeSiteAccess` 与 `DevStaticSiteController` 中的静态 Cookie 鉴权逻辑。
- [x] `PublishServiceImpl#validateDistArchive` 移除 `checkSensitivePatterns` 与 `SECRET_*` 正则，保留软链、路径穿越、`.env`、体积/文件数上限与 `index.html` 关键校验；`SiteConstant.BASELINE_CSP_HEADER` 移除 `img-src https:` 外泄通道。

---

### Task 3（M3）：Task 站点统一跨源点选桥接与前端 iframe 沙箱加固

**Files:**
- Modify: `builder-image/template/vite-plugin-wa-source-tagger.ts`
- Modify: `src/main/java/com/mcc/webagent/agent/builder/VueTemplateInitializer.java`
- Modify: `src/test/java/com/mcc/webagent/agent/builder/VueTemplateInitializerTest.java`
- Modify: `frontend/src/utils/previewInspector.ts`
- Modify: `frontend/src/utils/blocks.ts`
- Modify: `frontend/src/components/WebAppCanvas.vue`
- Modify: `frontend/tests/waSourceTagger.spec.ts`
- Modify: `frontend/tests/previewInspector.spec.ts`
- Modify: `frontend/tests/components.spec.ts`

**核心验收点：**
- [x] `waSourceTaggerPlugin()` 通过 `transformIndexHtml` 注入休眠式跨源点选探针（默认零激活，仅在 iframe 中收到合法 `wa-preview-inspector` `init` 消息后启用高亮、点击采集与 `Escape` 退出，按捕获的合法 `parentOrigin` 回传 `select`/`escape`）。
- [x] `VueTemplateInitializer` 移除 `patchStandardViteConfig` 与 `backfillLegacySourceTagger` 历史补丁逻辑，专注骨架初始化与依赖安装。
- [x] `previewInspector.ts` 删除旧同源 DOM 操作代码，统一通过 `postMessage` + `nonce` 协议通信；`WebAppCanvas.vue` 预览 iframe 固定设置 `sandbox="allow-scripts allow-same-origin allow-forms allow-downloads"` 与 `referrerpolicy="no-referrer"`。

---

### Task 4（M4）：`ChatModeHandler` 路线 B 轻量交互式卡片（后端 + 前端）

**Files:**
- Create: `src/main/java/com/mcc/webagent/agent/tool/RenderInteractiveWidgetTool.java`
- Create: `src/test/java/com/mcc/webagent/agent/tool/RenderInteractiveWidgetToolTest.java`
- Create: `frontend/src/utils/widgetSandbox.ts`
- Create: `frontend/src/components/InlineWidgetCard.vue`
- Create: `frontend/tests/inlineWidgetCard.spec.ts`
- Modify: `src/main/java/com/mcc/webagent/common/enums/ArtifactKindEnum.java`
- Modify: `src/main/java/com/mcc/webagent/common/constant/AgentPromptConstant.java`
- Modify: `src/main/java/com/mcc/webagent/agent/mode/ChatModeHandler.java`
- Modify: `src/test/java/com/mcc/webagent/agent/mode/ChatModeHandlerTest.java`
- Modify: `src/test/java/com/mcc/webagent/agent/mode/HarnessAgentExecutorMemoryIsolationTest.java`
- Modify: `frontend/src/types/sse.ts`
- Modify: `frontend/src/types/message.ts`
- Modify: `frontend/src/utils/blocks.ts`
- Modify: `frontend/src/components/MessageBlockList.vue`
- Modify: `frontend/src/components/ChatStream.vue`
- Modify: `frontend/src/views/WorkspaceView.vue`

**核心验收点：**
- [x] `ArtifactKindEnum` 新增 `INLINE_WIDGET("inline_widget")`；`RenderInteractiveWidgetTool`（`render_interactive_widget`）仅做非空与 64KB 体积上限校验，通过 `AgentEventMapper#emitArtifactUpdate` 推送并落库 `chat_message.blocks`。
- [x] `ChatModeHandler` 严格按 `!isIm` 隔离：仅 Web Profile 挂载 `render_interactive_widget` 并扩充 `CHAT_SYSTEM_PROMPT`，IM 私聊/群聊零挂载、提示词零污染；`CHAT_MAX_ITERS` 设为 `4`。
- [x] `widgetSandbox.ts` 单源生成安全 `srcdoc`；`InlineWidgetCard.vue` 自动按 `getSandboxOrigin()` 切换跨源双层 Proxy 与本地空源 `srcdoc` 沙箱，支持明暗主题同步、`ResizeObserver` 高度自适应（160~640px）、`sendPrompt` 追问闭环、源码查看/复制/全屏弹层与一键「转到 Task 深化（Promote）」。

---

## 3. 全量验证命令

```bash
# 后端编译与全量单测
./mvnw test

# 前端类型检查、单测与生产构建
cd frontend && pnpm run typecheck && pnpm run test && pnpm run build
```

## 4. 上线前宿主机最小配置清单（打 Tag 发布后）

1. 将 `sandbox.epsilon.beauty`（或未来独立根域）DNS A 记录解析至服务器公网 IP，并通过 1Panel 推送 SSL 证书至 `/root/web-agent/sandbox-certs/`（若主证书已含 `*.epsilon.beauty` 泛域名，可直接设 `SANDBOX_SSL_CERT_DIR=./certs`）；
2. 在宿主机 `/root/web-agent/.env` 追加：
   ```env
   MAIN_DOMAIN=www.epsilon.beauty
   SANDBOX_DOMAIN=sandbox.epsilon.beauty
   SANDBOX_SSL_CERT_DIR=./sandbox-certs
   WEBAGENT_SITE_SANDBOX_ORIGIN=https://sandbox.epsilon.beauty
   ```
3. 重启服务：`docker compose -f docker-compose.prod.yml up -d backend frontend`，验证：
   - `https://sandbox.epsilon.beauty/widget-proxy.html` 返回 `200` 且含 `Origin-Agent-Cluster: ?1` 与 `Content-Security-Policy`；
   - `https://www.epsilon.beauty/widget-proxy.html` 返回 `404`，主站响应含 `X-Frame-Options: DENY` 与 `Content-Security-Policy: frame-ancestors 'none';`；
   - Task 模式预览 & 点选、Chat 模式交互卡片渲染 / 追问 / 转 Task 全链路正常。
