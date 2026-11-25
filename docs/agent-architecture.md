# web-agent 架构设计（v3.2 · 多模式可扩展 MVP 最终冻结版）

> **状态**：MVP 架构最终冻结（已修复全部终审 Bug 与安全/运维边界细节），直接进入 M0 底座验证与 Agent Team 开发。
> **原则**：
> 1. **学习并优先复用 AgentScope Java 2.x 原生能力**（`HarnessAgent`、`DistributedStore`、`DockerFilesystemSpec`、`SandboxSnapshotSpec`、`subagentFactory`、`DurableRuntime`、`streamEvents`、`Plan Mode`、`Skill`），不重复造轮子；
> 2. **MVP 极简实现 + 后期零返工扩展**：MVP 仅落地「正常聊天 (`chat`)」与「构建应用 (`web_app`)」两个模式，但数据模型、事件协议、沙箱隔离与画布抽象原生兼容后期接入「PPT 生成 (`ppt`)」与「深度研究 (`deep_research`)」。

---

## 0. 已定决策与 v3 → v3.1 关键演进

### 0.1 已冻结核心决策（11 项）

| # | 维度 | 已定决策 | 架构影响 |
|---|---|---|---|
| 1 | **MVP 边界** | 后端全闭环（`chat` 纯对话 + `web_app` 构建/预览/代码/发布/回滚 + 记忆 + SSE 解耦 + Nginx 鉴权）+ 极简联调页/脚本 | 砍掉记忆管理 UI、成本看板、动态工具授权表、AgentRun 实现（保留扩展点） |
| 2 | **多应用模型（`{siteId}`）** | **一会话一应用**：`site` 去掉 `unique(user_id)` 并关联 `conversation_id`；目录 `/data/sites/{userId}/{siteId}/v{n}/` | 彻底解决多会话串站点与历史回访错版，与未来 `ppt` / `deep_research` 多会话模型 100% 统一；MVP 如需限额仅做业务校验 |
| 3 | **多模式路由（Kimi / v0 形态）** | **模式绑定到会话**（`chat` / `web_app` / 预留 `ppt`、`deep_research`）+「基于当前对话一键派生新模式会话」 | `chat` 零构建工具绝不误触发容器；避开同会话切 Agent 失忆、历史 `tool_call` 400 与 `DurableRuntime` 单绑定冲突；跨模式仍共享用户级 `MEMORY.md` |
| 4 | **统一 JWT 认证** | 自建极简 `sys_user` 表；登录返回 JWT 同时下发 `HttpOnly` Cookie，Redis 存登录态 | 一套 JWT 统一覆盖 REST、SSE（砍掉 `POST /api/chat/ticket`）和 Nginx `/_authz` |
| 5 | **静态站鉴权与安全预留** | `/sites/{uid}/{siteId}/` 与 `/sites-preview/{uid}/{siteId}/v{n}/` 均经 Nginx `auth_request /_authz` → Spring 直接查 Redis 校验 `currentUserId == pathUserId`（**不加 Caffeine 缓存、不碰 PG**） | 抽离 `preview-base-url` / `publish-base-url` 配置项，MVP 内测先走同域 + 基础 CSP 降复杂度；对外上线前切独立预览子域 + 隔离 Cookie |
| 6 | **不可变版本预览 + 一键发布** | 预览直访 `/sites-preview/{uid}/{siteId}/v{n}/`（**无需 `preview` 软链**，点击历史任意版本卡精准预览）+「代码」Tab 直读归档源码；点「发布」原子切换 `current` 软链至 `/sites/{uid}/{siteId}/` | 零长驻 Vite Dev Server、预览与发布 100% 一致、兼容未来无状态 FC 沙箱 |
| 7 | **零 Reload 静态 Nginx** | 一份固定静态正则 Nginx 配置 + 每站点仅一条原子软链 `current -> v{m}` | **彻底砍掉**动态生成 `conf.d/site-*.conf`、`nginx -t` 与 `nginx -s reload` |
| 8 | **通用画布协议（SSE）** | 非全局帧统一带可选 `source`；新增可多次更新的 `artifact_update`（`artifactId + kind + status: generating\|ready`）并落 `chat_message.blocks` | MVP `web_app` 推一次 `ready`，后期 PPT 逐页渲染与 DeepResearch 流式报告零协议破坏 |
| 9 | **`SandboxProfile` 与 `pnpm` 离线 Store** | `SandboxSpecFactory.create(SandboxProfile)` 按模式传显式派生 `sessionId`（如 `webapp:site-{siteId}`）；Builder 镜像改用预热 **`pnpm` 离线 Store** + 快照排除 `node_modules` | 消除 300MB 快照瓶颈，同时规避软链 `node_modules` 遇到增量装包和 Vite/Tailwind 解析报错 |
| 10 | **AgentScope 学习优先与动态模型槽位** | M0 源码调研 `DurableRuntime`（含 HITL `respond()`）、`subagentFactory`、`BaseStore` 跨模式记忆命名空间；模型改为 `Map<String, ModelSlotConfig>`（DashScope 直连 + 预留 OpenAI 兼容） | 优先由框架托管状态/队列/子 Agent；后期加 `ppt` / `research` 模型槽位零改代码 |
| 11 | **依赖与混合联调** | Boot `4.1.1` + MyBatis-Plus `3.5.17` + AgentScope `2.0.5` + `io.minio:minio`（接口隔离）；Windows 本地 Spring Boot + 远程 PG/Redis/MinIO + 本机 Docker Desktop + Linux Nginx 联调 | 静态发布抽象 `SiteLinkStrategy` 抹平 Windows/Linux 软链差异 |

### 0.2 v3 → v3.1 交叉验证修订要点

| 问题来源 | v3 隐患 | v3.1 定稿修正 |
|---|---|---|
| 多会话工作台冲突 | `site.unique(user_id)` + `/sites-preview/{uid}/` 单软链会导致新建会话覆盖旧站、切回历史会话串版 | 升级为 `{siteId}` 多应用模型 + 不可变版本预览 `/sites-preview/{uid}/{siteId}/v{n}/`（取消 `preview` 软链） |
| 聊天与写代码混杂 | 单一 `main` Agent 常驻构建工具，普通聊天可能误起容器；同会话动态换 Agent 会失忆/触发工具 400 | 采用**模式绑定会话**（`chat` 纯聊零构建工具 / `web_app` 构建应用）+「一键派生新模式会话」 |
| 后期 PPT / DeepResearch 返工 | `turn_end` 写死 `previewUrl`；缺 `source`、`WAITING_INPUT`、`usage_detail`、`artifact.meta`、`idx_artifact_conv` | 协议改 `artifact_update` + 全帧可选 `source`；补齐全部零负担预留字段与索引；`blocks` 持久化 `artifact` 块 |
| 同域 `<iframe>` 安全边界 | 误以为 `HttpOnly` 可防同源 `<iframe>` 越权调用 `/api/*` | 明确标注同源风险边界，配置化抽离预览域名 + 静态站加基础 CSP（`connect-src 'none'` 等），规划上线前切独立预览子域 |
| 软链 `node_modules` 隐患 | 软链外部目录在增量 `npm install` 及 Vite/Tailwind 依赖解析时易失败 | 改为镜像预热 `pnpm` 离线 Store（硬链接秒装、支持自由追加装包）+ 快照排除 `node_modules`，纳入 M0 实测 |

---

## 1. 产品形态与多模式交互（仿 Kimi + Vercel v0）

> **一句话定位**：类 Kimi / Vercel v0 的可扩展 Web Agent 工作台 —— 首页默认进入清爽的**纯聊天模式（`chat`）**，输入框下方提供能力胶囊；点击**「构建应用」（`web_app`）**进入网页编写工作台（左对话 + 右画布「`<iframe>` 预览 / 代码」+ 右上角「发布 / 回滚」），后期平滑插拔**「PPT」**与**「深度研究」**。

### 1.1 页面布局与交互流
1. **初始态 / `chat` 模式（仿 Kimi 首页）**：
   - 左侧栏：新建会话、历史会话列表（带模式图标：`对话` / `应用` / 预留 `PPT` / `研究`）；
   - 主区域：全宽居中对话流 + 底部输入框 + 模式胶囊（MVP 启用「构建应用」，可预留「PPT / 深度研究」灰态占位）；
   - 普通聊天**绝不拉起 Docker 沙箱**，具备用户级长期记忆与多轮上下文恢复。
2. **`web_app` 模式（点击「构建应用」胶囊进入，仿 v0 工作台）**：
   - 首次发送消息自动创建 `mode = "web_app"` 会话并绑定 1 个独立 `site`；会话内仍可正常纯文字讨论方案，由模型按意图决定何时改代码并构建；
   - 收到 `artifact_update(kind="web_app", status="ready")` 后，右侧自动展开 `WebAppCanvas`：支持「预览（`<iframe>`）」与「代码」Tab 切换，右上角提供「发布」与「版本回滚」；
   - 聊天流中的每一版构建卡片均持久化在 `chat_message.blocks`，刷新页面或回访历史会话时点击任意版本 `v{n}` 均可精准预览该版。
3. **跨模式衔接（一键派生）**：
   - 在 `chat` 会话里聊完需求后，可点击「基于此对话构建应用」：调用 `POST /api/chat/conversations/{id}/fork`（入参带 `targetMode`），后端将前序轮次压缩为结构化需求摘要写入新会话的 `chat_conversation.seed_context`；新会话首轮执行时由后端自动将其以 `<context_summary>` 前置注入到 AgentScope 输入中（进入新会话的真实 `AgentState`，而不只是写进 UI 业务表），同时延续用户级 `MEMORY.md`。

---

## 2. 运行时拓扑与多模式编排

> **参考文档**：[Harness 架构](https://java.agentscope.io/v2/zh/docs/harness/architecture) · [Subagent（子 Agent 与 subagentFactory）](https://java.agentscope.io/v2/zh/docs/harness/subagent) · [Filesystem（AbstractFilesystem / RemoteFilesystemSpec）](https://java.agentscope.io/v2/zh/docs/harness/filesystem) · [Agent & ReAct 基础](https://java.agentscope.io/v2/zh/docs/building-blocks/agent) · [Tool 定义与注册](https://java.agentscope.io/v2/zh/docs/building-blocks/tool) · [实战博客：Coding Agent 构建](https://java.agentscope.io/v2/zh/blogs/agentscope-v2-coding-agent)

```mermaid
flowchart TD
    Browser["浏览器（左侧会话栏 + 对话流 + 右侧通用 Canvas：WebApp / 未来 PPT / Report）"]
    Nginx["静态 Nginx（零动态 conf / 零 reload + 基础 CSP）"]
    Authz["Spring /internal/site-authz（Cookie JWT → Redis，不碰 PG）"]
    API["Spring Boot 4.1.1（统一 JWT + HttpOnly Cookie）"]
    Registry["AgentModeRegistry（按 conversation.mode 路由）"]
    ChatMode["Mode: chat（纯对话 HarnessAgent，无沙箱 / 无构建工具）"]
    WebAppMode["Mode: web_app（Web 对话 + 委派 Builder Runtime B）"]
    FutureMode["未来扩展: ppt / deep_research（插件式注册新 Handler）"]
    RuntimeB["Runtime B · 构建沙箱（Docker / 关记忆 / sessionId=webapp:site-{id}）"]
    Publish["PublishService（纯 Java，不进 LLM 工具面）"]
    PG[("PostgreSQL 15+（业务表 + AgentScope 官方表）")]
    Redis[("Redis（登录态 + 事件流 / 并发锁）")]
    MinIO[("MinIO（dist + src / 未来 ppt + report 归档）")]
    Disk[("/data/sites/{uid}/{siteId}/v{n} + current 原子软链")]

    Browser -->|"API / SSE（自动带 Cookie）"| Nginx --> API
    Browser -->|"/sites-preview/{uid}/{siteId}/v{n}/ & /sites/{uid}/{siteId}/"| Nginx
    Nginx -->|"auth_request /_authz"| Authz --> Redis
    Nginx -->|"静态托管（root /data）"| Disk

    API --> Registry
    Registry --> ChatMode
    Registry --> WebAppMode
    Registry -.-> FutureMode

    ChatMode -->|"AgentState / 用户级 MEMORY.md"| PG
    WebAppMode -->|"AgentState / 用户级 MEMORY.md"| PG
    API -->|"Turn 流 / 并发锁"| Redis
    WebAppMode -->|"受控委派"| RuntimeB
    RuntimeB -->|"沙箱回收前只读提取 dist + src"| Publish
    Publish -->|"归档 tar.gz"| MinIO
    Publish -->|"校验 base:'./' → 解包不可变 v{n}"| Disk
    API -->|"POST /api/sites/{siteId}/publish → 原子切 current"| Disk
```

### 2.1 模式策略矩阵（`AgentModeRegistry`）

| `mode` | `agent_id` | 挂载能力 | 沙箱配置（`SandboxProfile`） | 右侧 Canvas 渲染器 | 落地阶段 |
|---|---|---|---|---|---|
| `chat`（默认） | `chat` | PG 记忆 + 可选轻量只读工具，**物理剥离任何构建/沙箱工具** | 无 | 不展开 | **MVP** |
| `web_app` | `web-app` | Web 需求编排 + 委派 Runtime B（`web-builder`）+ `PublishService` | `Docker` + `IsolationScope.SESSION` + `webapp:site-{siteId}` | `WebAppCanvas`（预览 / 代码 / 发布） | **MVP** |
| `ppt` | `ppt-maker` | AgentScope [Skill](https://java.agentscope.io/v2/zh/docs/harness/skill)（排版规范）+ 大纲 HITL + 沙箱生成 PPTX/HTML | `Docker` + `IsolationScope.SESSION` + `ppt:conv-{convId}` | `PptCanvas`（分页预览 / 下载 `.pptx`） | **后期** |
| `deep_research` | `deep-researcher` | AgentScope [Plan Mode](https://java.agentscope.io/v2/zh/docs/harness/plan-mode)（大纲确认）+ 并行 [Subagent](https://java.agentscope.io/v2/zh/docs/harness/subagent) + [Compaction](https://java.agentscope.io/v2/zh/docs/harness/compaction) | 无（联网检索工具 + SSRF 防护） | `ReportCanvas`（流式报告 / 引用 / 导出） | **后期** |

**一条铁律（单向边界）**：
- 构建容器（Runtime B）永远不碰宿主机 `/data/sites`；
- 发布器（`PublishService`）是纯 Java 服务，不注册给 LLM，永远不执行模型生成的宿主机命令；
- 宿主 JVM 与沙箱的交互一律走 AgentScope `AbstractFilesystem` 契约，为 M5 切换阿里云 AgentRun 留好零改动通道。

### 2.2 `web_app` 委派 Runtime B 策略（M0 源码实测二选一）

Runtime B 必须**编程式装配**（纯 Markdown `subagents/builder.md` 无法独立切换 Docker 沙箱），M0 实测后二选一：
1. **优先评估 · AgentScope 原生同步 `subagentFactory`**：通过 `HarnessAgent.builder().subagentFactory(SubagentDeclaration, parentRc -> ...)` 装配 Runtime B，由框架原生把子事件带 `source` 透传进父 `streamEvents()`，并验证如何通过生命周期 Hook 在沙箱回收前确定性执行 `PublishService.stagePreview()`；
2. **备选兜底 · 显式受控工具 `build_and_preview_site(instruction)`**：`web-app` 注册纯 Java 工具，工具内驱动 Runtime B（带 `source = "web-builder"` 桥接全部 `streamEvents()` 到当前 Turn 流），构建成功立刻在沙箱关闭前执行 `PublishService.stagePreview()`，将 `{version, artifactId, previewUrl, summary}` 返回给主对话总结。

> 两种方式共同保证：**不触发二次沙箱冷启**、**构建过程全程流式可见**、**预览归档由 Java 代码确定性执行**。

---

## 3. 认证、静态站鉴权与安全边界

> **参考文档**：[Nginx `ngx_http_auth_request_module`](https://nginx.org/en/docs/http/ngx_http_auth_request_module.html) · [Nginx `try_files` 指令](https://nginx.org/en/docs/http/ngx_http_core_module.html#try_files)（静态配置见 [nginx-sites.conf](file:///d:/java_IdeaProjects/web-agent/docs/nginx-sites.conf)）

### 3.1 登录与统一一套 JWT
- MVP 自建极简 `sys_user` 表（用户名 + BCrypt 密码哈希），完全独立不耦合外部服务。
- `POST /api/auth/login` 校验成功后：
  1. 生成 JWT，并在 Redis 写入有效登录态 `auth:session:{jti} -> userId`（支持登出/踢下线）；
  2. 响应体返回 `{token, user}`，**同时**下发同域 Cookie：
     ```http
     Set-Cookie: access_token=<JWT>; Path=/; HttpOnly; SameSite=Lax; Max-Age=604800
     ```
- **三处统一复用同一份 JWT**：
  - **REST API**：优先读 `Authorization: Bearer <JWT>`，无头则降级读 `access_token` Cookie；
  - **SSE `EventSource`**：浏览器自动携带同域 Cookie，**无需 `POST /api/chat/ticket`**；
  - **Nginx 静态站与预览页**：浏览器访问 `/sites/{userId}/{siteId}/` 或 `<iframe src="/sites-preview/{userId}/{siteId}/v{n}/">` 加载静态资源时自动携带 Cookie，由 Nginx `auth_request` 透传给 Spring。

### 3.2 `/internal/site-authz` 鉴权契约
- 仅监听本机回源，Nginx 通过 `internal;` 禁止外网直访；**不碰 PG、不加 Caffeine 本地缓存**。
- 处理流程：
  1. 从 Cookie 读取 `access_token` 并验签；
  2. 查 Redis `auth:session:{jti}` 确认未注销，拿到 `currentUserId`；
  3. 从 `X-Original-URI` 解析路径中的 `pathUserId`（匹配 `^/sites/([0-9]+)/([0-9]+)(/.*)?$` 或 `^/sites-preview/([0-9]+)/([0-9]+)/v([0-9]+)(/.*)?$`）；
  4. 仅当 `currentUserId == pathUserId` 返回 **`204 No Content`**，其余一律返回 **`401 Unauthorized`**（禁止返回 `302`）。
  - *说明*：由于只有宿主 `PublishService` 能向 `/data/sites/{userId}/{siteId}/` 写入目录，只要校验 `currentUserId == pathUserId` 即可确保用户无法访问他人站点，同时保持**毫秒级纯 Redis 校验、零 PG 压力**。

### 3.3 同域 `<iframe>` 安全边界与上线演进约束
> **重要安全说明**：`HttpOnly` 仅防止 JS 读取 Cookie 字符串，**无法阻止同源 `<iframe>` 内 AI 生成的脚本携用户 Cookie 调用主站 `/api/*` 或访问 `window.parent`**；且同域下移除 `allow-same-origin` 会导致浏览器不发 `SameSite=Lax` Cookie 使 `/_authz` 返回 `401`。

- **MVP 简化落地（零多域名复杂度）**：
  1. 配置层抽离 `webagent.site.preview-base-url` 与 `webagent.site.publish-base-url`（MVP 内测均留空走同域）；
  2. [nginx-sites.conf](file:///d:/java_IdeaProjects/web-agent/docs/nginx-sites.conf) 为所有 `/sites/` 与 `/sites-preview/` 响应添加基础 `Content-Security-Policy` 纵深防护头（含 `connect-src 'none'; form-action 'none'; object-src 'none'; base-uri 'self'; frame-ancestors 'self'`，阻断生成站点直接 `fetch('/api/*')` 与表单跨接口提交；但同源无 `sandbox` 的 `<iframe>` 仍可通过 `window.parent.fetch` 绕过，故同域仅限内测）。
- **对外开放上线 / 接入外网抓取（DeepResearch）前必做**：
  - 将 `preview-base-url` / `publish-base-url` 切换为**独立子域**（如 `sites.yourdomain.com`），并签发**仅限站点子域、主站 `/api/*` 拒绝接受的隔离 Cookie**，彻底消除同源脚本越权风险。

---

## 4. 存储、模型与记忆

> **参考文档**：[上下文与 AgentState](https://java.agentscope.io/v2/zh/docs/building-blocks/context) · [Harness 记忆（Memory / Flush / Consolidation）](https://java.agentscope.io/v2/zh/docs/harness/memory) · [Workspace 工作区](https://java.agentscope.io/v2/zh/docs/harness/workspace) · [上下文压缩与 Compaction](https://java.agentscope.io/v2/zh/docs/harness/compaction) · [分布式存储集成总览](https://java.agentscope.io/v2/zh/integration/distributed) · [生产部署指南（Going to Production）](https://java.agentscope.io/v2/zh/docs/others/going-to-production) · [模型接入：DashScope](https://java.agentscope.io/v2/zh/integration/model/dashscope) · [模型接入：OpenAI 兼容](https://java.agentscope.io/v2/zh/integration/model/openai) · [阿里云百炼 Model Studio](https://help.aliyun.com/zh/model-studio/)

### 4.1 AgentScope 官方持久化（零自研存储层）
```xml
<dependency>
    <groupId>io.agentscope</groupId>
    <artifactId>agentscope-extensions-postgresql</artifactId>
    <version>${agentscope.version}</version>
</dependency>
```
> **M0 核查项**：AgentScope 2.x 已逐步将 `agentscope-extensions-postgresql` / `mysql` 统一到 **`agentscope-extensions-jdbc`**（`JdbcDistributedStore` / `JdbcAgentStateStore`）。M0 拉取 `2.0.5` 并查询 Maven Central 最新 `2.x`，若 `jdbc` 已稳定发布则直接采用，否则锁定 `agentscope-extensions-postgresql:2.0.5`。

- **统一装配**：`DistributedStore store = PostgresDistributedStore.create(dataSource);`，所有 `HarnessAgent` 均注入 `.distributedStore(store)`（`SandboxFilesystemSpec` 未配分布式 `AgentStateStore` 会在 `build()` 直接抛 `IllegalStateException`）。
- **Maven 仓库防坑**：阿里云镜像不代理 `io.agentscope` 扩展包，必须在 [pom.xml](file:///d:/java_IdeaProjects/web-agent/pom.xml) 显式添加 `id` 不为 `central` 的直连仓库：
  ```xml
  <repository>
      <id>maven-central-direct</id>
      <url>https://repo1.maven.org/maven2</url>
  </repository>
  ```

### 4.2 动态模型槽位配置（`Map<String, ModelSlotConfig>`）
不写死 3 个硬编码字段，配置层采用动态 Map 方便后期直接新增 `ppt` / `research` 槽位：
```yaml
webagent:
  models:
    slots:
      chat:     { provider: dashscope, model: qwen-plus }        # 纯聊天 & 需求理解
      builder:  { provider: dashscope, model: qwen3-coder-plus } # Vue 代码生成与修复
      memory:   { provider: dashscope, model: qwen-turbo }       # 记忆 Flush / 摘要派生
      # 后期直接加配置即可，零改代码：
      # ppt:      { provider: dashscope, model: qwen-max }
      # research: { provider: openai,    model: deepseek-reasoner, baseUrl: ... }
```
单轮内若同时消耗多个槽位（如 `chat` + `builder` + `memory`），终态按模型分摊写入 `chat_turn.usage_detail jsonb`。

### 4.3 记忆边界与跨模式共享
- **对话侧（`chat` 与 `web_app` 模式）**：
  - 短期 `AgentState` 按 `(agentId, userId, sessionId)` 隔离，避免不同模式会话串上下文；
  - 长期记忆 `MEMORY.md` / `memory/YYYY-MM-DD.md` 期望按 `userId` 跨模式共享：M0 实测 `PostgresBaseStore` 在 `IsolationScope.USER` 下是否把 `agentName` 拼进 namespace；**若拼进了 `agentName`，兜底方案是给 `BaseStore` 套一层极薄的命名空间归一化包装器**，将用户长期记忆固定映射到共享命名空间，无需推翻 `chat` / `web-app` 双 `agent_id` 设计；
  - MVP 默认启用 **PG `AgentState` + 基础记忆 Flush**，`Consolidation` 与 `Compaction` 设为配置开关。
- **构建沙箱侧（Runtime B）**：显式调用 `.disableMemoryHooks().disableMemoryTools()`，关闭记忆与钩子。

---

## 5. 长运行事件流与通用画布协议（Turn 与连接解耦）

> **参考文档**：[消息与事件系统（`streamEvents` / 32 类事件）](https://java.agentscope.io/v2/zh/docs/building-blocks/message-and-event) · [会话执行控制与中断/恢复（Session Execution Control）](https://java.agentscope.io/v2/zh/blogs/session-execution-control) · [任务编排模式（Task Orchestration）](https://java.agentscope.io/v2/zh/blogs/how-to-build-agent-harness/02-task-orchestration) · [SSE 事件规范参考](https://java.agentscope.io/v2/zh/service/sse-events) · [Spring MVC 异步流式响应（`SseEmitter`）](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-ann-async.html#mvc-ann-async-http-streaming) · [Redis Streams 官方文档](https://redis.io/docs/latest/develop/data-types/streams/) · [Nginx `proxy_buffering` 防缓冲](https://nginx.org/en/docs/http/ngx_http_proxy_module.html#proxy_buffering)

### 5.1 实现策略（M0 优先调研 `DurableRuntime`）
- **优先方案 · AgentScope 原生 `DurableRuntime`**：
  - M0 实测 `DurableRuntime` 的 Thread / Turn 队列、状态恢复、SSE cursor（`Last-Event-ID`）、`interrupt()` 以及 **HITL `pause / respond` 能力**（为后期 PPT 大纲确认和 DeepResearch Plan Mode 摸底）；若适配顺畅直接托管给框架。
- **兜底方案 · 轻量 Spring + Redis Stream `TurnRunner`**：
  - `POST /api/chat/turns`（入参带 `conversationId`、`content`）→ 写入 `chat_turn(status='RUNNING', mode=conversation.mode)`（靠唯一部分索引 `uk_turn_active` 防止同会话并发），提交后台执行，`<100ms` 返回 `turnId`；
  - 热事件流写入 Redis Stream `turn:{id}:events`（`MAXLEN ~ 5000`，TTL 1h），每帧带单调递增 `seq`；
  - `GET /api/chat/turns/{id}/events` → 支持 `Last-Event-ID` / `?after=` 通过 `XRANGE` 补帧后无缝接实时流，每 15s 发 `:\n\n` 心跳；
  - `POST /api/chat/turns/{id}/stop` → 触发 `agent.interrupt(ctx)` 并落 `STOPPED` 终态；
  - Turn 结束时将聚合后的结构化 `blocks`（含 `type: "artifact"` 块）落库 `chat_message`，终态与分模型用量 `usage_detail` 落库 `chat_turn`。

### 5.2 对外标准 9 类 SSE 帧（严禁透传 AgentScope 内部事件）
所有非全局帧统一携带可选 `source`（如 `"main"` / `"web-builder"` / 未来并行子 Agent ID），产物统一走可多次更新的 `artifact_update`：

```jsonc
{"id":"1", "type":"turn_start",     "data":{"turnId":1001,"conversationId":12,"mode":"web_app"}}
{"id":"2", "type":"status",         "data":{"source":"web-builder","text":"正在启动构建沙箱…"}}
{"id":"3", "type":"thinking_delta", "data":{"source":"main","text":"准备为咖啡店官网设计首页区块…"}}
{"id":"4", "type":"tool_start",     "data":{"source":"web-builder","callId":"c1","name":"execute","args":{"cmd":"pnpm run build"}}}
{"id":"5", "type":"tool_result",    "data":{"source":"web-builder","callId":"c1","status":"success","summary":"built in 3.8s","tail":"..."}}
{"id":"6", "type":"text_delta",     "data":{"source":"main","text":"站点已构建完成，可在右侧预览…"}}
{"id":"7", "type":"artifact_update","data":{
  "artifactId":42,
  "kind":"web_app",                                  // 未来扩展: ppt | research_report | document
  "status":"ready",                                  // generating（流式更新）| ready（终态）| failed
  "title":"咖啡店官网",
  "version":3,
  "previewUrl":"/sites-preview/7/15/v3/",            // 拼接 webagent.site.preview-base-url
  "downloadUrl":null,
  "meta":{"siteId":15,"canPublish":true}
}}
{"id":"8", "type":"usage",          "data":{"promptTokens":8123,"completionTokens":640,"elapsedMs":16420,"detail":{"chat":{"prompt":2100,"completion":180},"builder":{"prompt":6023,"completion":460}}}}
{"id":"9", "type":"turn_end",       "data":{"messageId":88,"finishReason":"stop"}}
```

> **历史会话还原闭环（规避消息分页盲区）**：
> 1. 收到 `artifact_update(status="ready")` 时，服务端将其作为 `{"type":"artifact","artifactId":42,"kind":"web_app","siteId":15,"version":3,"previewUrl":"..."}` 持久化进 `chat_message.blocks`，用于左侧时间线卡片渲染；
> 2. 为避免 60 轮长会话分页只拉取最近 20 条纯文字消息时漏掉第 35 轮的最新产物，会话详情接口 `GET /api/chat/conversations/{id}` 额外命中 `idx_artifact_conv` 索引直接返回 **`latestArtifact`**，刷新/切换历史会话时右侧画布一步到位恢复。

### 5.3 防断连必配项
```yaml
spring:
  mvc:
    async:
      request-timeout: -1   # 避免默认 30s 切断 SSE
server:
  compression:
    enabled: false          # 避免 gzip 缓冲攒帧
```
Nginx 侧配置见 [nginx-sites.conf](file:///d:/java_IdeaProjects/web-agent/docs/nginx-sites.conf)（关闭 `proxy_buffering`、`proxy_cache`、`gzip`，设置 `X-Accel-Buffering: no` 与 `600s` 超时）。

---

## 6. 沙箱抽象、预置模板与 `<1MB` 轻量快照

> **参考文档**：[沙箱（Sandbox）与跨调用快照恢复](https://java.agentscope.io/v2/zh/docs/harness/sandbox#%E8%B7%A8%E8%B0%83%E7%94%A8%E6%81%A2%E5%A4%8D-%3D-%E5%BF%AB%E7%85%A7) · [权限系统（Permission System / BYPASS）](https://java.agentscope.io/v2/zh/docs/building-blocks/permission-system) · [可控执行与安全边界](https://java.agentscope.io/v2/zh/blogs/how-to-build-agent-harness/04-controlled-execution) · [Compaction 与工具结果驱逐（ToolResultEviction）](https://java.agentscope.io/v2/zh/docs/harness/compaction) · [Vite `base` 配置](https://vite.dev/config/shared-options.html#base) · [Vite 相对路径构建（`base: './'`）](https://vite.dev/guide/build.html#relative-base) · [Vue Router Hash 模式（`createWebHashHistory`）](https://router.vuejs.org/guide/essentials/history-mode.html#Hash-Mode)

### 6.1 `SandboxSpecFactory` 与显式隔离键（防止多模式/多应用撞车）
不把镜像和 `IsolationScope` 写死在全局工厂，改为 `SandboxSpecFactory.create(SandboxProfile)`：
- **`WEB_APP` Profile（MVP）**：
  - 镜像：`webagent/builder:node20`；
  - 隔离策略：`IsolationScope.SESSION` + 显式传入带前缀的派生 `sessionId = "webapp:site-" + siteId`（同一站点的多次修改复用同一工作区，不同站点和未来不同模式 100% 物理隔离，绝不押宝底层实现是否拼 `agentName`）；
  - 资源与安全：
    - `cpuCount(2L)`、`memorySizeBytes(3L << 30)`、`network("agent-build-net")`；
    - **用户级沙箱并发限流**：解开 `unique(user_id)` 后，在 Redis 层增加单用户沙箱并发锁/计数（MVP 默认单用户同时最多运行 **1 个**沙箱容器），防止多开标签页并行构建打爆宿主机；
    - **容器环境变量白名单**：仅传 `CI=1` 等无害变量，**严禁注入 `NODE_ENV=production`**（否则 `pnpm install` 会跳过 `devDependencies` 导致 `vite: not found`；Vite 在 `vite build` 时会自动切生产模式），**严禁任何 API Key / 数据库密码入容器**；
    - **容器出口隔离**：`agent-build-net` 在上线/多人内测时通过防火墙屏蔽 RFC1918 私网段与宿主机端口（防止容器内探测本机 PG/Redis/MinIO）；若常用包均已预热进 `/opt/pnpm-store`，MVP 可直接配 `--internal` 断网模式彻底根治内网探测；
  - 防爆控成本：`ToolResultEviction`（仅回 exit code + 尾部 50 行）+ `maxIters = 80` + 同类错误连续失败熔断。
- **`PPT` Profile（后期预留）**：镜像 `webagent/ppt:py312-node20`、`IsolationScope.SESSION` + `sessionId = "ppt:conv-" + convId`。

### 6.2 Builder 镜像契约与 `pnpm` 离线 Store（修复环境变量与权限坑）
所有后端共用一份 `builder-image/Dockerfile`，满足 Harness 契约工具（`sh`、GNU `stat -c`、`grep -rHnF`、`sed`、`find`、`tar`、`base64`、`python3`）：

```dockerfile
FROM node:20-bookworm
RUN apt-get update && apt-get install -y --no-install-recommends \
      python3 git ca-certificates && rm -rf /var/lib/apt/lists/*
# 全局安装 pnpm（避免 corepack 缓存落在 /root 导致 USER agent 无权读取）
RUN npm install -g pnpm@9

# 用 ENV 全局生效（不要在 root 下 pnpm config set 写进 /root/.config/pnpm/rc）
ENV npm_config_registry=https://registry.npmmirror.com
ENV npm_config_store_dir=/opt/pnpm-store

# 预置可运行的 Vue 3 + Vite + Tailwind + Router(Hash) + Lucide 骨架，并预热离线 pnpm Store
WORKDIR /opt/vue-starter
COPY template/package.json template/pnpm-lock.yaml ./
RUN pnpm install --frozen-lockfile
COPY template/ ./

RUN useradd -m agent && mkdir -p /workspace \
 && chown -R agent:agent /workspace /opt/vue-starter /opt/pnpm-store
USER agent
WORKDIR /workspace
```

**轻量快照与增量装包设计（解决 300MB 快照 + 追加装包跨轮崩溃）**：
1. 放弃“把 `/workspace/node_modules` 软链到外部模板目录”（避免 AI 增量装包报错或 Vite/Tailwind 按 realpath 解析异常）；
2. 首次初始化拷贝 `/opt/vue-starter` 源码后执行 **`pnpm install --prefer-offline`**（基础包直接硬链接自 `/opt/pnpm-store`，耗时仅 1–2 秒；AI 在某轮 `pnpm add echarts` 追加新包后，下一轮新容器恢复时 `--prefer-offline` 会自动仅增量拉取镜像 Store 里缺失的新包，**绝不写死 `--offline` 导致 `ERR_PNPM_NO_OFFLINE_TARBALL` 崩溃**）；
3. 快照保存前排除/清理 `node_modules`（M0 实测 `SandboxSnapshotSpec` 排除能力或在快照前执行 `rm -rf node_modules`、容器恢复时执行 `pnpm install --prefer-offline`），使持久化快照始终保持 **`< 1MB`**；
   - *注（M5 AgentRun NAS）*：硬链接仅在同一挂载点内生效，M5 切到 `/mnt/nas/workspace` 跨挂载点时会自动退化为拷贝，且 NAS 本身可持久保留工作区，无需反复重建依赖；
4. 镜像契约自检命令：
   ```bash
   sh -c 'echo ok' && printf x | base64 | base64 -d && stat -c %Y /tmp \
     && grep -rHnF --include='*.txt' x /tmp; true
   ```

### 6.3 Vue / Vite 子路径与 CSP 兼容硬约束（写入模板与 Builder System Prompt）
1. `vite.config.ts` 强制 **`base: './'`**（相对路径），使同一份 `dist/` 无需重编即可在 `/sites-preview/{uid}/{siteId}/v{n}/` 与 `/sites/{uid}/{siteId}/` 下通用；
2. 路由强制 **`createWebHashHistory()`**（Hash 路由），防止深层路径 `./assets/` 错位；
3. **适配基础 CSP，防 AI 生成页面静默报错**：Builder System Prompt 必须写明两条硬规则 —— **所有第三方库一律通过 `pnpm add` 本地打包（严禁在 `index.html` 引入外链 CDN `<script>`）**；**静态展示数据一律用 ES Module `import` 引入（严禁运行时 `fetch('./data.json')` 或外部接口）**；
4. `PublishService` 校验阶段扫描 `dist/index.html`，发现 `src="/assets/`、`href="/assets/` 或外链 `<script src="http` 直接拒收并反馈给 Builder 修正。

### 6.4 后续演进：M5 阿里云 AgentRun（保留三条硬前提）
同份 `Dockerfile` 推阿里云企业版 ACR，FC 控制台建带日期后缀模板（如 `webagent-builder-node20-20261122`）：
1. 激活 MCP 三件套：`process_exec_cmd` / `read_file` / `write_file`；
2. 必填 `mcpServerUrl`；
3. 挂载 NAS + `workspaceRoot=/mnt/nas/workspace`（M0 先 `javap` 静态核查 `AgentRunFilesystemSpec` 路径派生规则，确认传入 `webapp:site-{siteId}` 后的实际 NAS 子目录隔离效果）。

---

## 7. 发布链、代码查看与零 Reload 静态 Nginx

> **参考文档**：[Filesystem（通过 `AbstractFilesystem` 只读提取产物）](https://java.agentscope.io/v2/zh/docs/harness/filesystem) · [MinIO Java SDK API 文档](https://min.io/docs/minio/linux/developers/java/API.html) · [Nginx `ngx_http_auth_request_module`](https://nginx.org/en/docs/http/ngx_http_auth_request_module.html) · [Nginx `try_files` 指令](https://nginx.org/en/docs/http/ngx_http_core_module.html#try_files)

### 7.1 两阶段发布流水线（不可变预览 + 原子发布/回滚）

```text
[阶段 1 · 构建后自动落不可变预览版本]
沙箱：pnpm run build → /workspace/dist/
  ↓ 沙箱回收前，通过 AbstractFilesystem 只读单次打包拉取（避开逐文件二进制读取坑）
PublishService.stagePreview(userId, siteId, turnId, fs):
  1. 校验    index.html 存在 / 禁止 "/assets/" 绝对路径 / 防 zip-slip 路径穿越与非法软链 /
             文件数与总体积上限 / 禁止 .env 与明显密钥模式
  2. 归档    dist.tar.gz → MinIO sites/{userId}/{siteId}/v{n}/dist-{hash}.tar.gz  (记 artifact)
             src.tar.gz  → MinIO sites/{userId}/{siteId}/v{n}/src-{hash}.tar.gz   (记 artifact，<500KB)
  3. 解包    /data/sites/{userId}/{siteId}/v{n}/      （不可变构建产物，直接承接 /sites-preview/{uid}/{siteId}/v{n}/）
             /data/sites/{userId}/{siteId}/v{n}-src/  （不可变源码快照，供「代码」Tab 毫秒直读）
  4. 落库    deploy_version(status=PREVIEW, site_id, turn_id, version=n, artifact_id, src_artifact_id)
             更新 site.preview_version = n, status = READY
  5. 通知    推送 artifact_update(kind="web_app", status="ready", version=n,
             previewUrl="/sites-preview/{userId}/{siteId}/v{n}/") 并写入 chat_message.blocks

[阶段 2 · 用户点击「发布」或「回滚」]
POST /api/sites/{siteId}/publish   (可选 version，默认 site.preview_version)
POST /api/sites/{siteId}/rollback  (指定历史 version = k)
  1. 校验 siteId 归属当前用户 & 目标目录 v{k} 完整（本地缺失则从 MinIO artifact 回补解包）
  2. 原子切换 current 软链 → v{k}（零重新构建、零 Nginx 配置写入、零 nginx reload）
  3. 落库更新 deploy_version(ACTIVE / ROLLED_BACK) 与 site.current_version = k
```

### 7.2 原子软链、热缓存回收与跨 OS 兼容抽象
- 抽象 `SiteLinkStrategy` 接口（每个站点仅维护 `current` 一条软链）：
  - **Linux 生产实现**：`ln -s v{k} current.tmp && mv -Tf current.tmp current`，单次 `rename(2)` 系统调用实现真正原子切换；
  - **Windows 开发实现**：降级为目录镜像/元数据指针，并由 Spring 开发态静态映射兜底联调。
- **本地磁盘定位为热缓存（防多站点不可变目录打满磁盘）**：
  - 每站点本地仅保留 `current` 指向版本 + 最近 **10 个**历史版本目录（`v{n}` 与 `v{n}-src`），超限异步清理宿主机本地目录；
  - 用户回访更早历史版本或回滚时，直接从 MinIO 对应 `artifact` 懒回补解包，兼顾零磁盘膨胀与任意版本可回溯。

### 7.3 「代码」Tab 只读接口（零容器唤醒）
- `GET /api/sites/{siteId}/files?version={n}`：校验 `siteId` 归属后直读 `/data/sites/{userId}/{siteId}/v{n}-src/` 返回文件树 JSON；
- `GET /api/sites/{siteId}/file?version={n}&path=src/App.vue`：路径规范化校验（严防 `..` 穿越）直接返回文本，`< 10ms` 响应，绝不唤醒 Docker 容器。

### 7.4 静态 Nginx 配置（零 Reload）
完整可直接部署的配置见 [nginx-sites.conf](file:///d:/java_IdeaProjects/web-agent/docs/nginx-sites.conf)：
- 正式站：`/sites/{userId}/{siteId}/` → `/data/sites/$1/$2/current/`（拆分为并列正则 `location`，规避嵌套正则覆盖 `$1/$2` 与 `regex + alias + try_files` 缺陷）；
- 不可变版本预览：`/sites-preview/{userId}/{siteId}/v{n}/` → `/data/sites/$1/$2/v$3/`（任意历史版本卡直接命中对应目录，永不串版）；
- 全路径挂载 `auth_request /_authz` 与基础 `Content-Security-Policy` 头。

---

## 8. 数据模型与 MVP 核心接口

### 8.1 数据表清单（详见 [schema.sql](file:///d:/java_IdeaProjects/web-agent/docs/schema.sql)）

| 表 | 归属 | 作用 |
|---|---|---|
| `agentscope_store` / `agentscope_*` | **AgentScope 官方表** | 工作区记忆、对话状态 `AgentState`、锁（官方扩展自建，不手写） |
| `sys_user` | MVP 业务表 | 极简用户账号（登录签发 JWT + Cookie） |
| `chat_conversation` | MVP 业务表 | 会话元数据：区分 `agent_id` 与 `mode`，`parent_conversation_id` + `seed_context` 承载跨模式派生首轮摘要注入 |
| `chat_turn` | MVP 业务表 | 轮次闸门、状态（预留 `WAITING_INPUT`）、`mode`、总用量与多模型分摊 `usage_detail jsonb` |
| `chat_message` | MVP 业务表 | UI 展示用结构化 `blocks jsonb`（含 `artifact` 块，与 `AgentState` 刻意解耦） |
| `site` | MVP 业务表 | 站点实体：去掉 `unique(user_id)`，关联 `conversation_id`，记录 `current_version` / `preview_version` |
| `artifact` | MVP 业务表 | 统一 MinIO 对象索引（`status: GENERATING/READY/FAILED`、`title`、可空 `bucket/object_key` 支撑流式先占位、`meta jsonb`、`idx_artifact_conv`） |
| `deploy_version` | MVP 业务表 | 预览与发布历史（关联 `site_id`、`turn_id`、`artifact_id`、`src_artifact_id`） |
| `tool_call_log` | MVP 业务表 | 工具调用审计日志（含 `source` 记录调用方 Agent 名称） |
| `agent_tool_grant` / `usage_daily` | M4 扩展表（注释留档） | 动态工具白名单、成本看板（MVP 暂不启用） |

### 8.2 MVP 核心 API 一览

| 分组 | 接口 | 说明 |
|---|---|---|
| 认证 | `POST /api/auth/register`、`POST /api/auth/login`、`POST /api/auth/logout` | 注册、登录（返回 JWT + 种 `HttpOnly Cookie` + 写 Redis）、注销 |
| 内部鉴权 | `GET /internal/site-authz` | Nginx `auth_request` 子请求：Cookie JWT → Redis → 比对 `currentUserId == pathUserId` → `204/401` |
| 会话管理 | `POST /api/chat/conversations`（含 `mode`）、`POST /api/chat/conversations/{id}/fork`（入参 `targetMode`）、`GET /api/chat/conversations`、`GET /api/chat/conversations/{id}`（含 `latestArtifact`）、`GET .../messages` | 按模式建会话、跨模式派生（落 `seed_context` 首轮注入）、列表、详情直返最新画布产物与分页消息 |
| 轮次与流 | `POST /api/chat/turns`（预留可选 `attachmentIds`）、`GET /api/chat/turns/{id}/events`、`POST /api/chat/turns/{id}/stop` | 提交 Turn（`<100ms`）、SSE 订阅与 `Last-Event-ID` 断线续传、停止中断 |
| 站点与代码 | `GET /api/sites`、`GET /api/sites/{siteId}`、`GET /api/sites/{siteId}/versions`、`GET /api/sites/{siteId}/files`、`GET /api/sites/{siteId}/file` | 多站点查询、版本历史、「代码」Tab 文件树与单文件直读 |
| 发布与回滚 | `POST /api/sites/{siteId}/publish`、`POST /api/sites/{siteId}/rollback` | 原子切换 `current` 上线 `/sites/{uid}/{siteId}/`、回滚到历史版本 |
| 通用产物（后期） | `GET /api/artifacts/{id}/content`、`GET /api/artifacts/{id}/download` | 承接后期 `ppt` / `deep_research` 非站点产物的鉴权预览与下载（不混入 `/data/sites/`） |

---

## 9. 依赖矩阵、包结构与混合联调拓扑

> **参考文档**：[AgentScope Java 快速开始](https://java.agentscope.io/v2/zh/docs/quickstart) · [AgentScope Java GitHub 仓库](https://github.com/agentscope-ai/agentscope-java) · [版本变更日志（Release Notes）](https://java.agentscope.io/v2/zh/docs/others/release-notes) · [Change Log](https://java.agentscope.io/v2/zh/docs/change-log) · [MyBatis-Plus 安装指南（Boot 4 Starter）](https://baomidou.com/getting-started/install/) · [MinIO Java SDK](https://min.io/docs/minio/linux/developers/java/API.html)

### 9.1 依赖矩阵与已知冲突

| 项 | 定稿选型 | 说明与处置 |
|---|---|---|
| Spring Boot | `4.1.1` | 从当前 [pom.xml](file:///d:/java_IdeaProjects/web-agent/pom.xml) 的 `4.0.9` 对齐到已验证的 `4.1.1` |
| ORM | `mybatis-plus-spring-boot4-starter:3.5.17` | 替换原骨架里的原生 `mybatis-spring-boot-starter:4.0.1` |
| AgentScope | `agentscope-harness:2.0.5` + `agentscope-extensions-model-dashscope:2.0.5` + `agentscope-extensions-postgresql:2.0.5` | 加 `maven-central-direct` 仓库；M0 顺手核查最新 `2.x` 与 `agentscope-extensions-jdbc` / `DurableRuntime` |
| 对象存储 | `io.minio:minio`（保留原 SDK） | 抽象 `ObjectStoragePort` 隔离；M0 冒烟同时跑 MinIO 上传 + DashScope 模型调用验证 `okhttp 5.3.2` 与 `4.12.0` 共存表现 |
| Jackson | Boot 4 (`tools.jackson:3.1.5`) 与 AgentScope (`com.fasterxml:2.21.5`) 共存 | 两棵包名独立共存，**两个 `ObjectMapper` 配置严禁混用** |
| Reactor | `3.8.7`（Boot 覆盖 AgentScope `3.8.2`） | 无需特殊处理 |

### 9.2 推荐单体分包结构
```text
com.mcc.webagent
├── common/         # Result<T>、ErrorCode、全局异常、Jackson 配置
├── auth/           # SysUser、JwtService、AuthInterceptor、AuthController、SiteAuthzController
├── storage/        # ObjectStoragePort、MinioObjectStorageAdapter
├── agent/
│   ├── config/     # AgentScopeProperties（Map 模型槽位）、DistributedStoreConfig、ModelFactory
│   ├── mode/       # AgentMode、AgentModeHandler、AgentModeRegistry、ChatModeHandler、WebAppModeHandler
│   ├── sandbox/    # SandboxProfile、SandboxSpecFactory（docker / 预留 agentrun）
│   ├── builder/    # BuilderSubagent / BuildAndPreviewTool、VueTemplateInitializer
│   └── event/      # AgentEventMapper（内部事件 → 9 类对外 SSE 帧，全帧带 source）
├── chat/           # Conversation（含 fork 派生）/ Turn / Message CRUD、TurnOrchestrator、SSE Controller
└── site/           # PublishService、DistValidator、SiteLinkStrategy（Linux 原子软链 / Windows 模拟）、SiteCodeReader、SiteController
```

### 9.3 混合联调拓扑
- **开发态（Windows 11）**：本地运行 Spring Boot（OpenJDK 21），TCP 直连远程服务器上的 PG / Redis / MinIO；Docker 沙箱优先连本机 Docker Desktop `28.3.2`（或远程 Docker API）；静态目录写入本地工作目录模拟联调；
- **集成验收态（Linux 服务器）**：JAR 部署至 Linux 服务器，切换 `SiteLinkStrategy` 为原子软链模式，启用 [nginx-sites.conf](file:///d:/java_IdeaProjects/web-agent/docs/nginx-sites.conf) 验证 `/sites-preview/{uid}/{siteId}/v{n}/`、`/sites/{uid}/{siteId}/` 与 `auth_request` 全链路。

---

## 10. M0 调研清单、MVP 里程碑与后期演进约束

### 10.1 M0 必做验证与源码调研（先摸清底牌再写业务）
1. **AgentScope 2.x 源码级调研（`javap` + 官方文档）**：
   - `PostgresAgentStateStore` / `PostgresBaseStore`（或 `JdbcDistributedStore`）实际建表 DDL、索引与 CAS 机制；
   - 核查 `BaseStore` / `RemoteFilesystemSpec(IsolationScope.USER)` 的命名空间规则，确认 `chat` 与 `web-app` 两个模式能否共享同一份用户级 `MEMORY.md`；
   - 核查 `DurableRuntime` 是否已包含在目标版本，同步评估其 Thread 队列、SSE cursor 与 **HITL `respond()`** 能力；
   - 核查 `HarnessAgent.builder().subagentFactory(...)` 同步透传机制与沙箱回收前挂载 `stagePreview()` 的最佳实践；
   - 静态阅读 `AgentRunFilesystemSpec` 确认传入 `webapp:site-{siteId}` 后的 NAS 子目录隔离方式（为 M5 留底，当前零云开销）。
2. **三方共存冒烟测试**：连远程 PG / Redis / MinIO 写最小集成测试，同时跑 **PG `DistributedStore` 重启恢复 + MinIO 上传 + DashScope 模型调用**，实证 `okhttp 5.3.2` 与 `io.minio` 共存表现。
3. **Builder 镜像与 `pnpm` 离线 Store 实测**：构建 `builder-image/Dockerfile`（`USER agent` 下验证 `npm_config_store_dir=/opt/pnpm-store` 生效），通过镜像契约自检，并实测 **“初始化骨架 → 追加 `pnpm add` 装包 → `pnpm run build` → 快照排除 `node_modules` → 新容器 `pnpm install --prefer-offline` 恢复”** 全链耗时与稳定性。

### 10.2 MVP 里程碑（M0 → M3，先对话后构建）

| 阶段 | 核心交付 | 验收标准 |
|---|---|---|
| **M0 · 底座验证** | `pom.xml` 对齐、AgentScope 源码调研报告、PG/MinIO/DashScope 冒烟、`builder` 镜像与 `pnpm` 快照实测 | 重启后对话状态不丢；MinIO 上传与模型调用并跑无冲突；增量装包 + 轻量快照恢复实测通过 |
| **M1 · 认证与 `chat` 对话闭环** | `sys_user` 登录（JWT + Cookie + Redis）、`/internal/site-authz`、`AgentModeRegistry` + `chat` 模式（PG 记忆 + Flush）、Turn 解耦 SSE 9 帧 + 停止 + 断线续传 + 会话派生接口 | 纯聊天响应流畅且绝不拉起容器；刷新/断网重连事件帧完整；停止按钮及时中断；跨重启记住用户偏好 |
| **M2 · `web_app` 构建闭环** | `WebAppModeHandler` + `SandboxProfile(WEB_APP)`（`webapp:site-{siteId}`）+ Runtime B（关记忆 + `pnpm` Vue 模板 + 日志截断）+ 委派与事件合流 | 多会话分别构建 2 个不同 Vue 站点互不覆盖；实时看到构建进度并产出 `dist/`，记录真实耗时与 `usage_detail` |
| **M3 · 不可变预览、发布与 Nginx 联调** | `PublishService`（校验 + MinIO 归档 + 源码归档 + 不可变 `v{n}` + 原子 `current` 软链）、代码查看接口、极简 Kimi/v0 联调页、Linux 静态 Nginx 联调 | 点击历史任意版本卡精准预览不串版；「代码」Tab 毫秒直读；点发布后登录可访 `/sites/{uid}/{siteId}/`，未登录/跨用户返回 `401`；一键回滚秒生效 |

### 10.3 后期演进约束（M4 · PPT & DeepResearch / M5 · 云化与对外开放）
1. **HITL 确认流（PPT 大纲确认 / DeepResearch Plan Mode）**：利用预留的 `chat_turn.status = 'WAITING_INPUT'`，补充 `require_confirm` SSE 帧与 `POST /api/chat/turns/{id}/respond` 恢复接口；
2. **流式画布渲染与非站点产物出口**：复用已有 `artifact_update` 帧（先插入 `artifact(status='GENERATING', bucket=null, object_key=null)` 拿稳定 `artifactId`，推送多次 `generating`，传完 MinIO 后回填并置 `READY`）；PPT 与 DeepResearch 产物不进 `/data/sites/`，统一走 `GET /api/artifacts/{id}/content` 与 `/download`；`POST /api/chat/turns` 启用预留的 `attachmentIds` 承接文件上传输入；
3. **联网检索防 SSRF（DeepResearch 必做）**：在网页抓取工具层严格禁止访问私有网段（`10.0.0.0/8`、`172.16.0.0/12`、`192.168.0.0/16`、`127.0.0.0/8`、`169.254.0.0/16`、`::1`）与重定向绕过，防止打穿本机 `/internal/site-authz` 或内网 PG/Redis/MinIO；
4. **独立预览子域（对外上线必做）**：启用 `webagent.site.preview-base-url` / `publish-base-url` 指向独立子域并切换隔离 Cookie，根治同源 `<iframe>` 脚本越权；
5. **M4 管理化 & M5 云沙箱**：按需开启 [schema.sql](file:///d:/java_IdeaProjects/web-agent/docs/schema.sql) 末尾的 `agent_tool_grant` / `usage_daily`，M5 通过 `SandboxSpecFactory` 灰度切至阿里云 AgentRun + NAS。

### 10.4 核心风险清单

| 风险 | 影响 | 缓解措施 |
|---|---|---|
| 同机 Docker 沙箱逃逸 | 宿主安全受损 | 不挂 `docker.sock` 与宿主机目录；非 root 用户 `agent`；独立受限网络；生产 M5 切 AgentRun |
| 密钥泄露进沙箱 | 模型/DB 凭据泄露 | 容器 env 严格白名单，沙箱内零凭据 |
| 同源 `<iframe>` 越权（XSS） | 生成页面脚本调用主站 API | MVP 静态站加基础 CSP（`connect-src 'none'`）仅限内测；对外上线前必切独立预览子域 + 隔离 Cookie |
| 构建产物恶意文件 / 路径穿越 | 污染宿主机文件 | `PublishService` 强制防 zip-slip、拒绝软链、限制文件数/体积、扫描 `.env` 与密钥模式 |
| 子路径静态资源 404 白屏 | 预览与发布页空白 | 模板强制 `base: './'` + `createWebHashHistory()`；发布校验拦截 `/assets/` 绝对路径 |
| 构建日志撑爆上下文 / 死循环 | token 成本失控 | `ToolResultEviction` 截断终端输出；`maxIters=80` 硬顶 + 同类报错连续失败熔断 |
| `okhttp 5` vs MinIO `4.12` 运行期冲突 | 上传或模型调用崩溃 | 接口层隔离 `ObjectStoragePort`，M0 冒烟即刻暴露；若真冲突可零业务改动替换为无 OkHttp 的 S3 客户端 |

---

## 11. 官方文档索引表（供 Agent Team 按模块直查）

> 面向 Agent Team 并发开发：以下 URL 均已实测可访问（HTTP 200），各模块负责 Agent 开发前应先精读对应条目，再结合 `javap` 核对所引入 jar 的实际方法签名。

### 11.1 M0 底座、依赖与分布式存储
| 主题 | 官方文档 URL | 开发必看要点 |
|---|---|---|
| AgentScope 快速开始与仓库 | https://java.agentscope.io/v2/zh/docs/quickstart | Maven 坐标结构、基础装配方式 |
| AgentScope 源码仓库 | https://github.com/agentscope-ai/agentscope-java | 核对 2.0.5 真实类签名、示例工程与 issue |
| 版本变更与演进说明 | https://java.agentscope.io/v2/zh/docs/others/release-notes | 确认 `2.0.5` 与最新 `2.x` 中 `jdbc` / `DurableRuntime` 差异 |
| 详细 Change Log | https://java.agentscope.io/v2/zh/docs/change-log | 检查快照反序列化重绑定、方言修复等细节 |
| 生产部署指南 | https://java.agentscope.io/v2/zh/docs/others/going-to-production | `DistributedStore` 一键装配、多副本恢复、状态持久化最佳实践 |
| 分布式存储集成总览 | https://java.agentscope.io/v2/zh/integration/distributed | `PostgresDistributedStore` / `JdbcDistributedStore` / Redis / OSS 后端对照 |
| MyBatis-Plus 安装 | https://baomidou.com/getting-started/install/ | `mybatis-plus-spring-boot4-starter` 引入规范 |
| MinIO Java SDK | https://min.io/docs/minio/linux/developers/java/API.html | `MinioClient` 上传/下载 tar 归档，做好 `ObjectStoragePort` 隔离 |

### 11.2 对话、上下文、记忆与多模式扩展
| 主题 | 官方文档 URL | 开发必看要点 |
|---|---|---|
| Harness 总架构 | https://java.agentscope.io/v2/zh/docs/harness/architecture | `HarnessAgent` 薄包装机制、Hook 优先级、`RuntimeContext` 共享对象 |
| Agent & ReAct 核心 | https://java.agentscope.io/v2/zh/docs/building-blocks/agent | 推理循环、基础 `call()` / `streamEvents()` 与中断语义 |
| 上下文与 AgentState | https://java.agentscope.io/v2/zh/docs/building-blocks/context | `AgentState` 与 Workspace 物理隔离、按 `(userId, sessionId)` 恢复 |
| Context & State 深度解析 | https://java.agentscope.io/v2/zh/blogs/how-to-build-agent-harness/03-context-and-state | 上下文窗口管理与状态边界设计模式 |
| Workspace 工作区 | https://java.agentscope.io/v2/zh/docs/harness/workspace | `MEMORY.md` / `sessions/` 等持久化工作区文件约定 |
| Harness 记忆系统 | https://java.agentscope.io/v2/zh/docs/harness/memory | Flush / Consolidation 机制、大小模型分流与 `.disableMemoryHooks()` |
| 上下文压缩（Compaction） | https://java.agentscope.io/v2/zh/docs/harness/compaction | 长对话压缩开关与 `ToolResultEviction` 截断超长工具输出 |
| Plan Mode（后期 DeepResearch） | https://java.agentscope.io/v2/zh/docs/harness/plan-mode | 研究大纲规划与 `plan_exit` HITL 审批流 |
| Skill 技能系统（后期 PPT） | https://java.agentscope.io/v2/zh/docs/harness/skill | 领域排版规范/工作流封装与复用 |
| Middleware 中间件 | https://java.agentscope.io/v2/zh/docs/building-blocks/middleware | 拦截推理/工具调用，用于审计落 `tool_call_log` 与失败熔断 |
| 模型接入总览 | https://java.agentscope.io/v2/zh/docs/building-blocks/model | 模型抽象接口与多模型槽位配置 |
| 模型集成：DashScope | https://java.agentscope.io/v2/zh/integration/model/dashscope | 通义千问（`qwen-plus` / `qwen3-coder` / `qwen-turbo`）接入配置 |
| 模型集成：OpenAI 兼容 | https://java.agentscope.io/v2/zh/integration/model/openai | 预留 OpenAI 兼容协议切换（DeepSeek / 中转网关） |
| 阿里云百炼 Model Studio | https://help.aliyun.com/zh/model-studio/ | API Key 获取、模型列表与限流参数 |

### 11.3 事件流、Turn 解耦与中断控制
| 主题 | 官方文档 URL | 开发必看要点 |
|---|---|---|
| 消息与事件系统 | https://java.agentscope.io/v2/zh/docs/building-blocks/message-and-event | `streamEvents()` 返回 `Flux<AgentEvent>` 与 32 类事件结构映射 |
| 会话执行控制（Interrupt/Durable） | https://java.agentscope.io/v2/zh/blogs/session-execution-control | 协作式中断 `interrupt()`、排队、暂停恢复与 HITL `respond()` |
| 任务编排深度解析 | https://java.agentscope.io/v2/zh/blogs/how-to-build-agent-harness/02-task-orchestration | Turn 编排、后台执行与状态流转设计 |
| SSE 事件参考 | https://java.agentscope.io/v2/zh/service/sse-events | SSE 事件字段设计、游标与 `Last-Event-ID` 续传参考 |
| Spring MVC 异步流式响应 | https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-ann-async.html#mvc-ann-async-http-streaming | `SseEmitter` 生命周期、超时配置（`request-timeout: -1`）与心跳 |
| Redis Streams | https://redis.io/docs/latest/develop/data-types/streams/ | `XADD MAXLEN ~`、`XRANGE` 断线补帧与 TTL 清理（兜底方案） |
| Nginx 防缓冲 | https://nginx.org/en/docs/http/ngx_http_proxy_module.html#proxy_buffering | `proxy_buffering off` 与 `X-Accel-Buffering: no` 防止 SSE 攒帧 |

### 11.4 委派、沙箱与 Vue 构建模板
| 主题 | 官方文档 URL | 开发必看要点 |
|---|---|---|
| Subagent 子 Agent | https://java.agentscope.io/v2/zh/docs/harness/subagent | `subagentFactory`、`SubagentDeclaration`、同步事件 `source` 透传与未来并行子 Agent |
| 工具定义与注册 | https://java.agentscope.io/v2/zh/docs/building-blocks/tool | 自定义 Java 工具（备选 `build_and_preview_site` 桥接方案） |
| Filesystem 文件系统抽象 | https://java.agentscope.io/v2/zh/docs/harness/filesystem | `AbstractFilesystem`、`RemoteFilesystemSpec` 与只读产物提取 |
| 沙箱与跨调用快照恢复 | https://java.agentscope.io/v2/zh/docs/harness/sandbox#%E8%B7%A8%E8%B0%83%E7%94%A8%E6%81%A2%E5%A4%8D-%3D-%E5%BF%AB%E7%85%A7 | `DockerFilesystemSpec`、`AgentRunFilesystemSpec`、`IsolationScope`、`SandboxSnapshotSpec` |
| 权限系统（Permission） | https://java.agentscope.io/v2/zh/docs/building-blocks/permission-system | 对话/构建双侧 `BYPASS` 权限模式与安全边界 |
| 可控执行深度解析 | https://java.agentscope.io/v2/zh/blogs/how-to-build-agent-harness/04-controlled-execution | 沙箱隔离、执行保护与失败熔断模式 |
| Coding Agent 实战解析 | https://java.agentscope.io/v2/zh/blogs/agentscope-v2-coding-agent | 代码生成 Agent 的 Prompt、文件工具与构建循环最佳实践 |
| Vite `base` 路径配置 | https://vite.dev/config/shared-options.html#base | `base: './'` 相对路径配置规范 |
| Vite 相对路径构建 | https://vite.dev/guide/build.html#relative-base | 同一份 `dist/` 同时兼容 `/sites-preview/{uid}/{siteId}/v{n}/` 与 `/sites/{uid}/{siteId}/` |
| Vue Router Hash 模式 | https://router.vuejs.org/guide/essentials/history-mode.html#Hash-Mode | `createWebHashHistory()` 避免子路径下相对静态资源 404 |

### 11.5 发布链与 Nginx 静态鉴权
| 主题 | 官方文档 URL | 开发必看要点 |
|---|---|---|
| Nginx `auth_request` 模块 | https://nginx.org/en/docs/http/ngx_http_auth_request_module.html | 子请求鉴权机制：`2xx` 放行、`401`/`403` 拦截、`X-Original-URI` 透传 |
| Nginx `try_files` 指令 | https://nginx.org/en/docs/http/ngx_http_core_module.html#try_files | `root /data` + 并列正则路由静态文件查找，避开 `regex + alias + try_files` 坑 |
