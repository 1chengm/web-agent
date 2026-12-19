# 通用 Task 工作模式、单层沙箱合并与 PostgreSQL Skill 体系（v0.7.0）技术实施方案

> **文档日期**：2026-12-19  
> **适用代码基线**：`web-agent` v0.6.7（Java 21 · Spring Boot 4.1.1 · AgentScope Java `2.0.5`）  
> **关联文档**：[系统架构设计文档](../agent-architecture.md) · [PostgreSQL Schema](../schema.sql) · [IM SuperAgent Router 计划](2026-12-05-im-superagent-router-trunk-plan.md)

**Goal:** 将原 `web_app` 模式升级为面向通用任务执行的 **`task`（工作模式）**：彻底取消原 `web_app`「主 Agent → `build_and_preview_site` → `web-builder` 子 Agent」的双层套娃结构，合并为单个直接挂载 Docker 沙箱与 `PostgresSkillRepository` 的通用 `HarnessAgent`；在保留 **Chat（纯聊天，无沙箱）** 与 **PPT（独立流水线，不动）** 的前提下，让 Task 模式同时具备 **Python / Node / Bash Skill 脚本执行、文件产物在线预览/下载、以及按需 Vue 网页应用构建与发布** 三大能力，并同步打通 Web 端 `Chat | Task | PPT` 体验与 IM SuperAgent Router 的 Skill 自动路由与文件回传。

**Architecture:**
1. **三态清晰分工**：保留轻量零沙箱的 `chat` 模式、独立流水线的 `ppt` 模式，将原 `web_app` 全链路干净重命名为 `task` 模式（`AgentModeEnum.TASK`），新增独立 `ModelSlotEnum.TASK` 槽位（回退链 `TASK -> CHAT`，彻底清理旧 `BUILDER` 槽位与 `WEB_BUILDER` 来源枚举）；Task 模式**禁用 Fork**，仅保留 `Chat -> Task | PPT` 的 Promote 与普通 Edit-Last。
2. **单层沙箱合并（单轮内 Lazy 懒启动 + 每轮隔离 Scratch）+ 记忆路由共存**：`TaskModeHandler` 每轮构造短生命周期 `HarnessAgent`（复用 `HarnessAgentExecutor.configureMemoryPolicy` / `executeAgent`，轮末 `close()`，不走单例缓存），每轮分配独立宿主机临时目录（`turn-{turnId}-{uuid}`）并在 `finally` 递归销毁以杜绝并发竞态与下架 Skill 残留；底层通过 `LazySandboxFilesystem extends SandboxBackedFilesystem` 绑定单轮 `LazyTaskSandboxSession`（纯讨论轮 0 容器/0 锁开销；仅当首次调用沙箱工具时才抢锁启动 `task:conv-{conversationId}` 容器、还原 PG 快照并灌入当轮 `.skills-cache` 与 `/workspace/uploads/`）。非群聊时**显式构造** `new RoutedSandboxFilesystem(lazyFs, memoryRoutes)` 传入 `.abstractFilesystem(...)`（严禁混用 `.filesystemRoute(...)` 以防 2.0.5 降级为 `CompositeFilesystem` 导致 `ShellPathPolicy.noShell()`）；群聊继续执行物理四禁隔离。
3. **双向文件闭环 + 默认干净工作区 + 渐进式提示词 + 3 个确定性轻量工具**：容器启动后不再无条件初始化 Vue 或强制 `pnpm build`，`TASK_SYSTEM_PROMPT` 保持通用精简，改为通过 `init_web_app`（懒创建/绑定 `siteId` + 拷入骨架 + 按需返回 `VUE_SCAFFOLD_GUIDE`）、`stage_web_preview`（唯一一次 `pnpm run build` + 校验 + 同容器当轮自修复 + 不可变预览发布）、`publish_workspace_files`（脚本产出文件安全提取入 MinIO + 推送 `WORKSPACE_FILE` 产物）协作，已绑定站点或携带 `<selected_elements>` 时按需注入 `VUE_VISUAL_EDIT_GUIDE`；并保留宿主机受控的 `WebFetchAgentTool`（容器默认 `--network=none` 彻底断网）。输入侧同步打通 **Web 与 IM（飞书/QQ）文件/图片附件上传 → MinIO(`UPLOAD`) → 懒注入 `/workspace/uploads/`**（只读保护且排除出 PG 快照）。
4. **PostgreSQL 运行时 Skill 仓库 + 统一 `/api/skills/**` 资源路径 + 一步式 GitHub 导入**：引入官方 `agentscope-extensions-skill-postgresql-repository:2.0.5`（2 个 Spring Bean：`skillRepository` + `@Primary enabledSkillRepository`）；领域类与路由彻底去 `Admin` 前缀（`SkillController` `/api/skills/**` + `SkillServiceImpl` + `SkillManagerModal.vue`），当前由 `AdminRoleInterceptor` 守卫 `/api/skills/**`（排除 `/api/skills/available`）便于未来按角色/归属权平滑演进至用户私有 Skill；引入 `agentscope-extensions-skill-git-repository:2.0.5` 供一步式从公开 HTTPS 仓库拉取并经 `SkillSecurityScanner` 扫描（`SAFE` / `CAUTION` 落库留痕、`DANGEROUS` 硬拦截返回 findings）；容器懒启动时将当轮 `MarketplaceStager` 物化后的 `.skills-cache` 经 `StdinDockerSandbox.uploadFilesBatch()` 单次 POSIX tar 原子灌入 `/workspace/.skills-cache`。

**Tech Stack:** Java 21 · Spring Boot 4.1.1 · AgentScope Java `2.0.5` (`agentscope-harness` / `agentscope-extensions-jdbc` / `agentscope-extensions-skill-postgresql-repository` / `agentscope-extensions-skill-git-repository`) · MyBatis-Plus 3.5.17 · PostgreSQL 15+ · Redis · MinIO 9.0.4 · Docker (`node:20-bookworm-slim` + Python 3 + Bash) · Vue 3 + Pinia + Tailwind v4 · JUnit 5 + Mockito。

---

## 0. 全局设计冻结、架构全景与工程规约

### 0.1 目标运行时拓扑

```mermaid
flowchart TD
    WebUI["Web 工作台（Chat | Task | PPT 三态切换）"]
    IM["飞书 / QQ 开放平台长连接 WS"]
    Router["ChannelRouter\nFast Path: /task /ppt /publish /stop\nSlow Path: 动态注入轻量 Skill 摘要"]

    ChatMode["ChatModeHandler\n轻量无沙箱 + SharedUserMemoryStore"]
    TaskMode["TaskModeHandler（单层通用沙箱 Agent）\n每轮短生命周期 HarnessAgent + LazySandboxFilesystem\n+ RoutedSandboxFilesystem + HarnessSkillMiddleware"]
    PptMode["PptModeHandler\n原生 POI 责任链流水线（保持现状不变）"]

    PGSkill[("PostgreSQL\nagentscope_skills\nagentscope_skill_resources\n(PostgresSkillRepository 只读)")]
    AdminGit["ADMIN 后台 / API（AdminRoleInterceptor）\nGitSkillRepository 一步式拉取公开 HTTPS\n→ SkillSecurityScanner(SAFE/CAUTION/DANGEROUS) → save()"]
    PGMem[("PostgreSQL\nSharedUserMemoryStore\n(MEMORY.md / memory/)")]
    PGSnap[("PostgreSQL\nJdbcSnapshotSpec + SandboxExecutionGuard\n(<1MB 源码快照 + 租约锁)")]

    Sandbox["StdinDockerSandbox\n隔离键: task:conv-{convId}\n单轮内 Lazy 懒启停 + --network=none\nNode 20 + pnpm 9 + Python3 常用库 + Bash\n注入 .skills-cache 与 /workspace/uploads/"]
    Tools["受控确定性工具（零 Sub-Agent 嵌套）\n1. init_web_app（懒绑 siteId + 拷骨架）\n2. stage_web_preview（构建校验自修复 + 预览）\n3. publish_workspace_files（产物入 MinIO）\n4. WebFetchAgentTool（宿主机 SSRF 安全抓取）"]

    Canvas["ArtifactCanvas 三态动态画布\nWebAppCanvas | FileArtifactCanvas | PptCanvas"]
    IMOut["IM 出站交付策略\nTaskDeliveryStrategy\nWEB_APP 预览卡 + WORKSPACE_FILE 文件直传"]

    WebUI --> ChatMode & TaskMode & PptMode
    IM --> Router
    Router -->|"纯闲聊 / 问答"| ChatMode
    Router -->|"建站 / 命中 Skill SOP"| TaskMode
    Router -->|"PPT 生成"| PptMode

    AdminGit -->|"写入"| PGSkill
    TaskMode -->|"只读加载 + .skills-cache tar 投影"| PGSkill
    TaskMode -->|"memory 路径路由"| PGMem
    TaskMode -->|"工作区操作 / execute"| Sandbox
    Sandbox <-->|"启动还原 / 轮末落快照"| PGSnap
    TaskMode --> Tools
    Tools -->|"WEB_APP / WORKSPACE_FILE"| Canvas & IMOut
```

### 0.2 已冻结的 7 项核心设计决策

| # | 决策项 | 冻结方案 | 关键约束与演进预留 |
| :-: | :--- | :--- | :--- |
| 1 | **产品与模式边界** | Web 端与后端保留 **Chat / Task / PPT** 三态；`web_app` 合并主/子 Agent 并升级为通用 `task` 模式；`ppt` 独立不动；新增 `ModelSlotEnum.TASK`（回退 `CHAT`，彻底移除旧 `BUILDER` 与 `WEB_BUILDER`） | IM 维持轻量 `CHAT` 主干不阻塞 + `TASK` 沙箱分支 + `PPT` 分支；**Task 模式禁用 Fork**，仅保留 `Chat -> Task/PPT` Promote 与普通 Edit-Last |
| 2 | **工作区与发布机制** | 默认干净 `/workspace` + 3 个显式确定性轻量工具（`init_web_app`、`stage_web_preview`、`publish_workspace_files`）+ Web/IM 双向输入附件灌入 `/workspace/uploads/` | 彻底移除 `BuildAndPreviewSiteTool` 与 `WebBuilderServiceImpl` 的 Sub-Agent 套娃；保留同容器内产物校验报错→当轮自修复闭环；`./uploads` 排除出 PG 快照 |
| 3 | **沙箱生命周期** | **单轮内 Lazy 懒启动（仅首次调沙箱工具时才抢锁启容器、恢复快照并注入 `.skills-cache` 与 `/workspace/uploads/`；纯讨论轮 0 容器开销；轮末清理大依赖并落快照销毁）** | 隔离键升级为 `task:conv-{conversationId}`；通过 `LazySandboxFilesystem extends SandboxBackedFilesystem` 显式装配 `RoutedSandboxFilesystem`（避开 2.0.5 `CompositeFilesystem` 降级陷阱） |
| 4 | **Skill 仓库与同步** | 运行时用官方 `PostgresSkillRepository`（`writeable=false`）；管理端由 `AdminRoleInterceptor` 实时守卫，用 `GitSkillRepository` 一步式拉取并经 `SkillSecurityScanner`（`SAFE`/`CAUTION` 落库留痕、`DANGEROUS` 硬拦截） | `createIfNotExist=false`，DDL 统一纳入 `docs/schema.sql`；未来 V2 支持用户私有 Skill 时直接链式叠加 `RuntimeContextSkillRepository` |
| 5 | **沙箱镜像与网络** | 复用升级 `builder-image/Dockerfile`（预装轻量高频 Python 包 + 中文字体），容器默认 **`--network=none` 彻底断网** | 沿用 `SandboxSpecFactory` 密钥环境变量黑名单 + `UserSandboxLock`；联网检索走宿主机 `WebFetchAgentTool` |
| 6 | **文件产物展示与回传** | 新增 `ArtifactKindEnum.WORKSPACE_FILE`；新增 **`GET /api/artifacts/{id}/raw`** 鉴权流式预览（保留 `/content` 给 PPT JSON 不冲突），安全栅格图/PDF 放行 inline、HTML/SVG 严格防 XSS；`ConversationDetailVO` 返回 `workspaceFiles` 多产物列表；IM 签名公开下载白名单扩展至 `PPT_FILE + WORKSPACE_FILE` | 复用现有 `artifact` 表与 MinIO 归档；Web 端消息流卡片 + 右侧 `FileArtifactCanvas` 与 `WebAppCanvas` 共存切换；IM 端支持飞书直传与 QQ 公网签名 URL |
| 7 | **重命名与迁移** | 全链路干净重命名 `web_app` → `task`（枚举、表数据、API、前端、IM 彻底下线 `/web` 只保留 `/task`）；解除建会话强绑定 `siteId`；IM `/publish` 仅匹配**已绑定 `site` 且存在预览版**的 `TASK` 分支 | `docs/schema.sql` 提供显式迁移脚本刷历史库；`ChannelRouter` Slow Path 动态注入轻量 Skill 摘要与 `<attached_files>` 上下文 |

### 0.3 强制遵守的工程规约（阿里巴巴 Java 开发手册嵩山版）

- **100% 构造器注入（零 `@Autowired`）**：`src/main/java` 统一使用 Lombok `@RequiredArgsConstructor` + `private final`，多 Bean 注入字段配合 `@Qualifier`（由 `lombok.config` 自动透传至构造器）。
- **严格单向分层**：`controller` / `channel/gateway` → `service` → `manager` → `mapper`；`manager` 严禁依赖 `service`；`channel/router` 与 `rpc/http` 严禁依赖 `service.*` 或 `mapper.*`。
- **Jackson 2 规范**：后端统一使用 `JsonUtils` 与 `@Qualifier("jackson2ObjectMapper")`（`com.fasterxml.jackson.databind.ObjectMapper`），严禁混用 Spring Boot 4 默认 Jackson 3（`tools.jackson.*`）。
- **多参数封装 `*Param`**：Service / Manager / Strategy 方法超过 2 个业务参数一律封装至 `com.mcc.webagent.model.param.*Param`。
- **审计时间自动填充**：依赖 `AuditMetaObjectHandler` + `@TableField(fill = FieldFill.INSERT / INSERT_UPDATE)`，严禁透传 `OffsetDateTime now`。
- **零启动自动 DDL**：严禁引入 Flyway 或让第三方库在生产自动建表，所有表结构与历史迁移脚本统一归口 [docs/schema.sql](../schema.sql)。

---

## 1. 依赖引入与 PostgreSQL Schema / 迁移设计

### 1.1 `pom.xml` 新增官方 Skill 扩展依赖

`agentscope-extensions-jdbc:2.0.5` 仅涵盖 `JdbcDistributedStore`（会话状态、BaseStore、沙箱快照、执行租约锁），不包含 Skill 仓库。需在 [pom.xml](../../pom.xml) 的 AgentScope 依赖区追加以下两个官方模块（与 `${agentscope.version}` 保持 `2.0.5` 对齐）：

```xml
<!-- AgentScope 2.0.5 Skill Repositories (PostgreSQL 运行时仓库 + Git 管理端导入源) -->
<dependency>
    <groupId>io.agentscope</groupId>
    <artifactId>agentscope-extensions-skill-postgresql-repository</artifactId>
    <version>${agentscope.version}</version>
</dependency>
<dependency>
    <groupId>io.agentscope</groupId>
    <artifactId>agentscope-extensions-skill-git-repository</artifactId>
    <version>${agentscope.version}</version>
</dependency>
```

### 1.2 PostgreSQL 官方 Skill 表 DDL（纳入 `docs/schema.sql`）

与 `PostgresSkillRepository.builder(dataSource).schemaName("public").skillsTableName("agentscope_skills").resourcesTableName("agentscope_skill_resources").createIfNotExist(false)` 严格对齐（表结构来自 AgentScope 官方 `postgresql-repository.md` 规范）：

```sql
-- =====================================================================
-- 3.10 AgentScope Skill 仓库官方表（关闭框架自动 DDL，纳入 schema.sql 统一管控）
-- =====================================================================
create table if not exists public.agentscope_skills (
    id            bigserial    primary key,
    name          varchar(255) not null unique,
    description   text         not null,
    skill_content text         not null,
    source        varchar(255) not null,
    metadata_json text         null,
    created_at    timestamp    default current_timestamp,
    updated_at    timestamp    default current_timestamp
);

create table if not exists public.agentscope_skill_resources (
    id               bigint       not null,
    resource_path    varchar(500) not null,
    resource_content text         not null,
    created_at       timestamp    default current_timestamp,
    updated_at       timestamp    default current_timestamp,
    primary key (id, resource_path),
    foreign key (id) references public.agentscope_skills (id) on delete cascade
);
```

> **Skill 启停与元信息约定**：无需改动官方表结构，利用 `agentscope_skills.metadata_json`（标准 JSON 字段）存储平台管理元信息：
> ```json
> {
>   "enabled": true,
>   "gitRepoUrl": "https://github.com/org/skills.git",
>   "gitBranch": "main",
>   "gitSubPath": "data-analysis",
>   "scanVerdict": "SAFE",
>   "updatedBy": 1
> }
> ```
> 通过自定义轻包装或 `SkillFilter` 过滤 `enabled=false` 的 Skill，既 100% 兼容官方 `PostgresSkillRepository`，又支持后台秒级上架/下架。

### 1.3 历史数据迁移 SQL（`web_app` → `task`，人工刷库执行）

在 [docs/schema.sql](../schema.sql) 末尾「增量迁移 SQL」区段追加幂等刷数脚本（供升级发版前手动执行）：

```sql
-- =====================================================================
-- 6. v0.7.0 迁移脚本：web_app 全链路重命名为 task（幂等，上线前人工执行）
-- =====================================================================
begin;

update chat_conversation
   set mode = 'task',
       agent_id = 'task',
       updated_at = now()
 where mode = 'web_app' or agent_id = 'web-app';

update chat_turn
   set mode = 'task'
 where mode = 'web_app';

update channel_task
   set mode = 'task',
       updated_at = now()
 where mode = 'web_app';

update channel_task_event
   set mode = 'task'
 where mode = 'web_app';

commit;
```

#### 历史会话 `AgentState` 与旧站点工作区兼容性说明

1. **`AgentState` 零丢失**：核查 [AgentStateManager.java](../../src/main/java/com/mcc/webagent/manager/AgentStateManager.java#L63) 确认，`JdbcAgentStateStore` 的主键是 `(agentUserKey, sessionId, "agent_state")`，**不绑定 `agent_id`**，因此将 `chat_conversation.agent_id` 从 `'web-app'` 刷为 `'task'` 后，所有历史对话上下文自动无缝衔接。
2. **历史老站点源码平滑衔接**：新 `task` 会话的沙箱隔离键为 `task:conv-{conversationId}`。若历史老会话已存在 `site` 记录且 `site.preview_version != null`（旧快照存于 `webapp:site-{siteId}`），首次在 `task:conv-{convId}` 中执行 `init_web_app` 或检测已有绑定站点且 `/workspace` 为空时，直接从 MinIO 下载该站点最新版本的 `src.tar.gz`（`ArtifactKindEnum.SITE_SRC`）通过 `StdinDockerSandbox.uploadFilesBatch()` 解压还原至 `/workspace`，彻底避免老快照孤岛问题。

---

## 2. Phase 1：Skill 仓库体系、GitHub 同步与通用镜像升级

### 2.1 `AgentScopeAutoConfiguration` 与配置属性扩展

1. 在 [WebAgentProperties.java](../../src/main/java/com/mcc/webagent/config/WebAgentProperties.java) 新增 `Skill` 嵌套配置类（前缀 `webagent.skill`）：
   - `schemaName`（默认 `"public"`）
   - `skillsTableName`（默认 `"agentscope_skills"`）
   - `resourcesTableName`（默认 `"agentscope_skill_resources"`）
   - `cacheRootDir`（默认 `${java.io.tmpdir}/web-agent-skills-cache`）
   - `gitCacheRootDir`（默认 `${java.io.tmpdir}/web-agent-skill-git`）
   - `routerSummaryTtlSeconds`（默认 `60`，供 `ChannelRouter` 缓存轻量 Skill 目录摘要）
   - `maxResourceBytes`（默认 `1_048_576`，单文件 1MB 防巨型二进制入库）
2. 在 [WebAgentProperties.java](../../src/main/java/com/mcc/webagent/config/WebAgentProperties.java) 的 `Sandbox` 配置中：
   - 将 `network` 默认值明确为 `"none"`（彻底断网）；
   - 将默认镜像名升级为 `webagent/task-sandbox:v1`（保留配置可覆盖，向后兼容）。
3. 在 [AgentScopeAutoConfiguration.java](../../src/main/java/com/mcc/autoconfigure/AgentScopeAutoConfiguration.java) 注册两个明确职责的 Skill Repository Bean：
   - `skillRepository`（`LazyPostgresSkillRepository`，`writeable(true)`、`createIfNotExist(false)`）：供 `SkillRepositoryManager` 读写管理；
   - `enabledSkillRepository`（`@Primary`，`EnabledSkillRepositoryDecorator` 包装 `skillRepository`）：供 `TaskModeHandler` 与 `SkillSummaryProvider` 运行时仅读取 `enabled=true` 的 Skill。

### 2.2 统一 Skill 领域管理（`/api/skills/**`）、角色鉴权拦截与一步式 Git 导入

新增分层组件（严格单向依赖 `SkillController -> SkillService -> SkillRepositoryManager`，领域类与路由不带 `Admin` 前缀以平滑支持未来用户私有 Skill）：

- **真实后端角色鉴权拦截器（`AdminRoleInterceptor`）**：
  - 在 `WebMvcConfig` 注册 `AdminRoleInterceptor` 拦截 `/api/admin/**` 与 `/api/skills/**`（显式放行 `/api/skills/available`，顺序在 `AuthTokenInterceptor` 之后）；
  - 通过 `UserAccountManager.hasRole(userId, RoleCodeEnum.ADMIN)` 实时查询 `user_roles` / `roles`，非管理员直接抛出 `403 FORBIDDEN`，确保撤权即时生效不受 7 天 JWT 有效期影响。
- **安全扫描门禁（`SkillSecurityScanner`）**：
  - 复用 `agentscope-harness:2.0.5` 内置 `io.agentscope.harness.agent.skill.curator.SkillSecurityScanner`（实际枚举分级：`SAFE` / `CAUTION` / `DANGEROUS`）。
  - 无论手动创建/编辑，还是从 Git 仓库导入，**落库 PG 前强制执行静态扫描**：
    - `SAFE` / `CAUTION`：允许落库并将 `scanVerdict` 写入 `metadata_json` 留痕（沙箱本身具备 `--network=none` + 非 root `agent` + 密钥黑名单 + `.skills-cache` 只读四重隔离，常见脚本类 Skill 的 `CAUTION` 可安全运行）；
    - `DANGEROUS`：默认硬拦截并拒绝落库，返回详细 `findings` 列表供管理员排查。
- **一步式 Git 仓库导入/同步链路**：
  - 接口：`POST /api/skills/import-git`（入参 `SkillGitImportRequest`：`repoUrl`, `branch`, `overwrite`）。
  - 协议白名单校验：仅允许 `https://github.com/...`、`https://gitee.com/...`、`https://cnb.cool/...` 等受控公开 HTTPS 仓库（拒绝 `file://`、内网 IP 与非法协议，防 SSRF）。
  - 实现：构造临时 `GitSkillRepository(repoUrl, branch, tempDir, sourceLabel, false)` → 调用 `sync()` + `getAllSkills()` → 逐个跑 `SkillSecurityScanner` 校验 → `DANGEROUS` 归入 `blocked` 返回 findings，`SAFE`/`CAUTION` 补充 `metadata_json`（`enabled=true`, `gitRepoUrl`, `gitBranch`, `scanVerdict`）后调用 `skillRepository.save(skills, overwrite)` 落库 PG → `finally` 清理临时目录并失效 `SkillSummaryProvider` 缓存；响应统一返回结构化 `imported / skipped / blocked`。
- **统一 `/api/skills/**` 接口矩阵（全部走 `GET` / `POST` 语义）**：
  - `GET /api/skills/available`（所有登录用户可读）：返回当前已启用的平台公共 Skill 名称与一句话简介，供前端 Task 模式展示「可用技能列表」引导。
  - `GET /api/skills`（当前由 `AdminRoleInterceptor` 守卫）：列表（返回 `name`、`description`、`source`、`enabled`、`resourceCount`、`scanVerdict`、`updatedAt`）
  - `GET /api/skills/{name}`：详情（含 `SKILL.md` 正文与所有 `resources` 文件路径及内容）
  - `POST /api/skills/save`：新增或更新 Skill（含 `SKILL.md` 与 `scripts/`、`references/` 多文件）
  - `POST /api/skills/{name}/toggle`：启停开关（修改 `metadata_json.enabled`）
  - `POST /api/skills/{name}/delete`：删除 Skill
  - `POST /api/skills/import-git`：从 GitHub / Git 仓库拉取并扫描入库

### 2.3 升级 `builder-image/Dockerfile` 为通用三语言轻量沙箱镜像

当前 [builder-image/Dockerfile](../../builder-image/Dockerfile) 已基于 `node:20-bookworm-slim` 包含 Node 20 + pnpm 9 + `python3` + `bash` + `/opt/vue-starter`。升级改造要点：

1. 安装 `python3-pip`（装完依赖后清理 pip 缓存，避免镜像膨胀）及轻量高频数据处理/可视化/文档解析包：
   - 数据与计算：`pandas`、`numpy`、`scipy`（可选，视镜像体积决定）
   - 图表与图像：`matplotlib`、`pillow`、`seaborn`
   - 办公文档：`openpyxl`、`python-docx`、`pypdf`、`reportlab`、`markdown`
   - 中文字体：`fonts-noto-cjk`（关键！避免 `matplotlib` 生成中文图表出现豆腐块乱码）
2. 保留非 root 用户 `agent`、`/opt/vue-starter` 与 `/opt/pnpm-store` 预热结构不变；
3. 新增 `/opt/venv`（或系统 site-packages）确保非 root `agent` 用户可直接 `python3 script.py` 调用全部预装库，且在 `--network=none` 下零联网报错。
4. 镜像标签升级为 `webagent/task-sandbox:v1`，预计增量约 280~350MB，整体控制在合理体积内。

---

## 3. Phase 2：合并为单层通用 Task 沙箱 Agent（核心重构）

### 3.1 架构减重：从「双层套娃」到「单层沙箱 Agent」

| 维度 | 旧架构（`web_app` v0.6.x） | 新架构（`task` v0.7.0） |
| :--- | :--- | :--- |
| 运行时层数 | 2 层（`WebAppModeHandler` 主 Agent → `BuildAndPreviewSiteTool` → `WebBuilderServiceImpl` 子 Agent） | **1 层（`TaskModeHandler` 直接运行带沙箱的 `HarnessAgent`）** |
| 上下文同步 | 主 Agent 总结 `instruction` 转译给子 Agent，丢失细节且多一次推理消耗 | 模型直接持有完整多轮对话 + 沙箱工具 + Skill 目录 + 长期记忆 |
| 沙箱隔离键 | `webapp:site-{siteId}`（强耦合 `site` 表） | **`task:conv-{conversationId}`**（与 `site` 解耦，建站时才懒创建 `site`） |
| 容器初始化 | 无条件拷 Vue 骨架 + `pnpm install` + 轮末强制 `pnpm build` | **默认干净 `/workspace`**，按需调 `init_web_app` / `stage_web_preview` / `publish_workspace_files` |
| Skill 能力 | 完全禁用（`disableDynamicSkills`） | **原生接入 `PostgresSkillRepository` + `.skills-cache` tar 投影 + `ShellPathPolicy.sandbox`** |

### 3.2 单轮内 Lazy 沙箱执行生命周期（`TaskModeHandler` + `LazyTaskSandboxSession` + `LazySandboxFilesystem`）

```text
1. 构建单轮 LazyTaskSandboxSession 与 LazySandboxFilesystem（继承 SandboxBackedFilesystem，初始未持有容器，0 锁开销）
   - 会话状态：AgentStateStore 保持 sessionId = "chat-" + convId，与历史会话及 Edit-Last 无缝衔接；
   - 沙箱隔离键：task:conv-{conversationId}（仅在 ensureStarted() 时交给 SandboxManager）；
   - 输入附件：若当轮（或会话已绑定）存在 kind=UPLOAD 的输入附件，在提示词中告知模型路径 /workspace/uploads/<safeFilename>，并在容器懒启动时从 MinIO 批量灌入。
2. 装配 RoutedSandboxFilesystem（解决沙箱与跨模式长期记忆共存，且避开 2.0.5 CompositeFilesystem 陷阱）：
   - 主文件系统 = LazySandboxFilesystem（继承 SandboxBackedFilesystem，承接 /workspace 与 execute Shell）；
   - 若 !ctx.disableLongTermMemory()（非群聊）：
     显式构造 new RoutedSandboxFilesystem(lazyFs, Map.of("MEMORY.md", remoteMemoryFs, "memory", remoteMemoryFs))
     传入 .abstractFilesystem(routedFs)，严禁再调 .filesystemRoute(...)，确保 HarnessAgent.Builder 自动选择 ShellPathPolicy.sandbox("/workspace")；
   - 若 ctx.disableLongTermMemory()（群聊）：
     直接传入 .abstractFilesystem(lazyFs)，严格执行物理四禁隔离（disableMemoryHooks / disableMemoryTools / disableWorkspaceContext / disableTranscript）。
3. 构造每轮短生命周期 Task HarnessAgent（try-with-resources 轮末 close()，复用 HarnessAgentExecutor.configureMemoryPolicy / executeAgent，不走单例缓存）：
   - 模型槽位：ModelSlotEnum.TASK（缺失回退 CHAT）；
   - 启用 Skill：skillRepository(enabledSkillRepository)（不调 disableDynamicSkills()），宿主机暂存目录使用每轮隔离临时目录 turn-{turnId}-{uuid}（finally 递归清理），框架自动识别 ShellPathPolicy.sandbox("/workspace")；
   - 文件与 Shell 工具：TaskFilesystemTools（write_file / write_files / edit_file / read_file / list_files / grep_files，Vue 骨架锁动态生效，只读保护 .skills-cache/ 与 uploads/，已移除冗余 run_build）+ 框架内置 ShellExecuteTool (execute)；
   - 确定性领域工具：init_web_app（按需返回 VUE_SCAFFOLD_GUIDE）、stage_web_preview（唯一构建与校验）、publish_workspace_files、WebFetchAgentTool；
   - 中间件：TurnOptionsMiddleware + ToolArgsCaptureMiddleware + TaskCircuitBreakerMiddleware；
   - 视觉点选与 Vue 规则渐进式注入：仅当会话已绑定 siteId 或存在 <selected_elements> 时按需注入 VUE_VISUAL_EDIT_GUIDE。
4. 首次触发任意沙箱工具时，LazyTaskSandboxSession.ensureStarted() 在双重检查锁内执行一次：
   - 获取单用户并发锁 UserSandboxLock.acquire(userId, stopRequested)；
   - 构造 task:conv-{conversationId} 与 DockerFilesystemSpec（network="none"、密钥黑名单、JdbcSnapshotSpec）；
   - SandboxManager.acquire() + sandbox.start()（还原该会话上次 PG 快照）并绑定至 LazySandboxFilesystem；
   - 将 enabled=true 的 Skill 经 MarketplaceStager 物化后通过 StdinDockerSandbox.uploadFilesBatch(...) 单次 POSIX tar 原子灌入 /workspace/.skills-cache/（scripts/ 文件 0755）；
   - 将会话绑定的 UPLOAD 附件从 MinIO 批量灌入 /workspace/uploads/<safeFilename>。
5. finally 确定性收尾（若本轮未触发过 ensureStarted() 则 0 开销直接跳过）：
   - 暂存并清除线程中断标志，确保清理与容器销毁不被跳过；
   - 清理重型与临时目录：rm -rf /workspace/node_modules /workspace/dist /workspace/.skills-cache /workspace/uploads /tmp/*.tar.gz；
   - 正常结束：sandboxManager.release() + sandboxManager.persistState()（将 <1MB 干净源码/脚本工作区落 PG 快照）；
   - 中断/超时：跳过快照直接 sandbox.shutdown() 防止脏状态污染；
   - 释放租约 lease.close() 与 UserSandboxLock。
```

> **重要实现细节（必须避坑）**：
> - **`StdinDockerSandbox` 快照排除清单升级**：在 [StdinDockerSandbox.java](../../src/main/java/com/mcc/webagent/agent/sandbox/StdinDockerSandbox.java#L67-L72) 的 `SNAPSHOT_EXCLUDES` 中追加 `"./.skills-cache", ".skills-cache", "./__pycache__", "__pycache__", "./.venv", ".venv", "./uploads", "uploads"`，双保险防止 Skill 缓存、Python 字节码或 20MB 用户上传附件触发 16MB 快照上限熔断。
> - **`TaskFilesystemTools` 骨架保护动态化**：原 [BuilderFilesystemTools.java](../../src/main/java/com/mcc/webagent/agent/builder/BuilderFilesystemTools.java#L80-L87) 硬锁了 `vite.config.ts` / `src/main.ts` 等文件；重构为 `TaskFilesystemTools` 后保留写并发公平锁 `ReentrantLock`、批量写 `write_files` 和路径防穿越，但骨架文件锁定仅对已存在 Vue 工程基线时生效，且禁止模型覆写 `/workspace/.skills-cache/`（只读保护，防 Prompt 注入篡改 Skill 脚本）。
> - **Task 会话 Fork 禁用**：在 `ConversationServiceImpl.forkConversation` 校验若源会话为 `TASK` 模式直接拒绝并返回清晰提示，仅保留 `Chat -> Task / PPT` 的 Promote 与普通 Edit-Last，彻底避免多分支沙箱快照分叉漂移。

### 3.3 三个确定性轻量工具详细契约（替代原 `build_and_preview_site`）

#### 工具 1：`init_web_app`
- **定位**：当用户明确需要创建或改造交互式 Vue 网页应用时调用（幂等）。
- **输入参数**：`title`（可选，应用标题）。
- **确定性执行逻辑**：
  1. 检查当前会话 `chat_conversation` 是否已绑定 `site`（通过 `site.conversation_id` 查询）：
     - 若未绑定：**懒创建 `site` 记录**（`status = EMPTY`，`workspace_ref = task:conv-{convId}`）并关联当前会话；
     - 若已绑定老站点且 `/workspace/package.json` 不存在，且 MinIO 存在历史 `SITE_SRC` 归档：先从 MinIO 还原老版本源码 tar 至 `/workspace`；
  2. 调用现有 [VueTemplateInitializer.java](../../src/main/java/com/mcc/webagent/agent/builder/VueTemplateInitializer.java) 幂等拷贝 `/opt/vue-starter/.` 并执行离线 `pnpm install --prefer-offline` + 补拷 `vite-plugin-wa-source-tagger.ts`。
- **返回**：JSON `{ "success": true, "siteId": 123, "workspace": "/workspace", "message": "Vue 3 + Vite + Tailwind 工作区已就绪" }`。

#### 工具 2：`stage_web_preview`
- **定位**：Vue 源码编写完成后，由模型显式调用进行构建、安全校验与不可变预览版本发布。
- **输入参数**：`title`（可选）、`summary`（可选，本轮修改摘要）。
- **确定性执行逻辑**：
  1. 校验当前会话已初始化 Vue 工程并持有 `siteId`；
  2. 在当前容器内执行 `cd /workspace && pnpm run build` 并断言 `/workspace/dist/index.html` 存在；
  3. 打包 `/tmp/dist.tar.gz` 与 `/tmp/src.tar.gz` 并下载至 JVM；
  4. 调用 `PublishService.validateDistArchive(distTarGz)` 执行纯 Java 安全校验（`index.html`、相对路径 `base: './'`、禁外链 `<script>`、防 zip-slip、体积/文件数上限）：
     - **校验不通过**：直接返回 `{ "success": false, "validationErrors": [...] }` 给当前 Task Agent，**模型立即在同一容器、同一轮推理中根据精确报错修改代码并重新调用 `stage_web_preview`**（天然保留自修复闭环，且不再受限于固定 1 轮）；
  5. 校验通过：调用 `PublishService.stagePreview(...)` 归档 MinIO、落盘 `/data/sites/{uid}/{siteId}/v{n}/`、推送 `artifact_update(kind=WEB_APP, status=READY)` SSE 事件，并返回 `{ "success": true, "siteId": ..., "version": vN, "previewUrl": ... }`。

#### 工具 3：`publish_workspace_files`
- **定位**：当 Skill 脚本（Python / Node / Bash）在容器内生成了需要交付给用户查看或下载的文件（如 PNG/SVG 图表、CSV/XLSX 表格、PDF/DOCX 文档、HTML/Markdown 报告等）时调用。
- **输入参数**：
  - `files`（必填数组，最多 10 个元素）：每项含 `path`（容器内相对 `/workspace` 路径）、`title`（可选展示标题）、`description`（可选简述）。
- **确定性安全校验与执行逻辑**：
  1. 路径防穿越校验：规范化路径必须严格落在 `/workspace/` 内，禁止读取 `.env*`、`.skills-cache/`、`node_modules/` 与软链接逃逸；
  2. 体积与数量上限：单文件 ≤ 20MB（可配置），单轮最多发布 10 个文件；
  3. 从容器 `downloadFiles` 拉取字节流，自动探测 MIME `contentType`（结合后缀与魔数校验），计算 SHA-256；
  4. 上传 MinIO（对象键 `workspace-files/{userId}/{conversationId}/{turnId}/{uuid}-{safeFilename}`），写入 `artifact` 表（`kind = WORKSPACE_FILE`，`status = READY`，`meta` 记录 `sourcePath`、`previewMode`、`extension`）；
  5. 推送 `artifact_update(kind=WORKSPACE_FILE, status=READY, artifactId, title, previewUrl="/api/artifacts/{id}/raw", downloadUrl="/api/artifacts/{id}/download", meta)` SSE 事件（持久化至 `chat_message.blocks`，刷新零丢失）；
  6. 返回 `{ "success": true, "artifacts": [{ "artifactId": ..., "filename": ..., "previewUrl": ..., "downloadUrl": ... }] }`。

---

## 4. Phase 3：IM SuperAgent Router 感知、双向文件接入与多产物回传

### 4.1 全链路重命名与指令升级

- `AgentModeEnum`：`WEB_APP("web_app", "web-app", true)` → **`TASK("task", "task", true)`**，`canPromoteTo` 调整为 `CHAT -> TASK | PPT`。
- IM Fast Path 指令升级：[ChannelRouter.java](../../src/main/java/com/mcc/webagent/channel/router/ChannelRouter.java) **彻底下线 `/web`**，统一使用 **`/task`**（`/help` 文案、群小时限流字段 `web -> task` 与 [AgentPromptConstant.java](../../src/main/java/com/mcc/webagent/common/constant/AgentPromptConstant.java) 同步更新）。
- `ChannelRouteDecision` 动作枚举：`START_WEB_APP` → **`START_TASK`**，继续保留 `PUBLISH_WEB_APP`（或 `PUBLISH_SITE`）；但 **`/publish [#seq]` 精准过滤**：`ChannelRouter` 与 `ChannelTaskCoordinator` 仅将**已绑定 `site` 且存在预览版**（或处于 `PREVIEW / PUBLISHED` 态）的 `TASK` 分支视为可发布网页应用，避免把纯 Python/数据分析任务误判为建站任务。

### 4.2 IM 入站文件/图片接收与 `ChannelRouter` Slow Path 增强

1. **IM 文件/图片入站（飞书 + QQ）**：
   - `FeishuWsGateway` / `FeishuBotHttpClient` 支持解析飞书 `file` / `image` 消息（调用飞书消息资源接口下载字节流）；
   - `QqWsGateway` / `QqBotHttpClient` 支持解析 QQ `attachments`（按公网安全 URL 下载字节流）；
   - `ChannelIngressServiceImpl` 校验权限（DM 需已绑定，群聊未绑定成员拒绝文件上传防滥用）与 `FileSceneEnum.ATTACHMENT` 白名单/20MB 上限，统一落 MinIO 生成 `ArtifactPO(kind=UPLOAD)` 并透传 `attachmentIds` 给 `TurnService.submitInternalTurn(...)`；同时将 `<attached_files>` 文件名列表注入路由上下文。
2. **`ChannelRouter` Slow Path 动态注入轻量 Skill 目录**：
   - 新增轻量缓存协作者 `SkillSummaryProvider`（不依赖 `service`/`mapper`，放于 `agent/skill/` 并被 `ChannelRouter` 安全注入，严格遵守 `channel/router` 分层禁令）：
     - 从只读 `PostgresSkillRepository` 拉取 `enabled=true` 的 Skill，仅保留 `name` 与截断至 80 字的 `description`，按 TTL 60 秒内存缓存（管理端变更时主动失效）。
   - `ChannelRouter` 构造 Slow Path 提示词时，将轻量列表拼入 `<available_skills>` 段（如 `- data-analysis: 分析 CSV/Excel 数据并生成统计图表`）：
     - 普通问答/闲聊/概念咨询 → `DIRECT_CHAT`（留在轻量 `CHAT` 主干，不启容器）；
     - 明确建网页应用、携带待处理数据附件、或请求明显匹配 `<available_skills>` 中某个需要脚本/文件处理的 SOP → `START_TASK`（或命中已有活跃 Task 分支则 `CONTINUE_TASK`）；
     - 做演示文稿 → `START_PPT`。

### 4.3 `TaskDeliveryStrategy` 多产物 IM 回传（替代 `WebAppDeliveryStrategy`）

将 [WebAppDeliveryStrategy.java](../../src/main/java/com/mcc/webagent/strategy/channel/delivery/WebAppDeliveryStrategy.java) 升级为 `TaskDeliveryStrategy`（绑定 `AgentModeEnum.TASK`），`TurnCompletionResult` 新增 `publishedWorkspaceFiles` 列表，在单轮终态支持**两种产物并存交付**：

1. **网页应用预览产物（`builtSiteVersionInTurn != null`）**：完全沿用现有逻辑——DM 附工作台预览链接 + `/publish` 指引，群聊不下发 403 工作台链接、引导回复 `/publish #seq` 获取免登公开链接，并记录 `PREVIEW_READY` 控制面里程碑事件。
2. **Skill 工作区文件产物（`publishedWorkspaceFiles` 非空）**：
   - 同步将 [ArtifactServiceImpl.openPublicSignedDownload](../../src/main/java/com/mcc/webagent/service/impl/ArtifactServiceImpl.java#L114-L126) 白名单从 `PPT_FILE` 扩展至 **`PPT_FILE + WORKSPACE_FILE`**（强制 `Content-Disposition: attachment` + `X-Content-Type-Options: nosniff`）；
   - 飞书渠道：复用 `FeishuChannelStrategy` 的 `im/v1/files` 文件直传，超限或失败时降级附带 HMAC 签名下载直链，并同步记录 `FILES_READY`（新增 `ChannelTaskEventTypeEnum`）控制面里程碑回流主干；
   - QQ 渠道：优先以 HMAC 签名公网 HTTPS URL 走 `QqBotChannelStrategy` 富媒体上传并附带签名下载直链（群聊同样绝不下发个人工作台链接）。
3. **顺手修复已知重启补偿缺口**：在 `TurnPersistenceManager.reconcileOrphanTurns()` 中补充对遗留 `channel_task(status='RUNNING')` 的重启收敛（置为 `FAILED` 并补记一条 `FAILED` 控制面事件），避免进程异常重启后 `/tasks` 永久残留僵尸「处理中」任务。

---

## 5. Phase 4：Web 前端升级（`Chat | Task | PPT` + `FileArtifactCanvas` + Skill 管理台）

### 5.1 模式切换与状态层

- **输入框模式切换与文件上传**：[Composer.vue](../../frontend/src/components/Composer.vue) 与新会话引导区展示清晰的 **Chat / Task / PPT** 三态切换（前端 `mode` 协议值同步从 `'web_app'` 改为 `'task'`）；同时在 `task` 模式开放附件上传按钮（支持 `csv / xlsx / json / pdf / docx / txt / md / zip / 图片`，复用 `/api/artifacts/upload`），并隐藏 `task` 会话的 Fork 入口。
- **会话创建解耦与多产物刷新恢复**：新建 `task` 会话时不再强依赖 `siteId`；`ConversationDetailVO` 新增 `workspaceFiles: List<WorkspaceFileArtifactVO>` 字段，刷新页面时同时恢复 `siteStore`（若有 `site`）与 `fileArtifactStore`（全部已发布 `WORKSPACE_FILE`）；SSE 收到 `artifact_update(kind='web_app')` 自动展开 `WebAppCanvas`，收到 `artifact_update(kind='workspace_file')` 自动追加至 `fileArtifactStore` 并展开 `FileArtifactCanvas`。

### 5.2 三态画布 `ArtifactCanvas.vue` 与 `FileArtifactCanvas.vue`

升级 [ArtifactCanvas.vue](../../frontend/src/components/ArtifactCanvas.vue) 支持三类画布按当前选中产物动态切换（同一 Task 会话同时拥有 WebApp 与 File 产物时提供顶部快速切换）：
- `PptCanvas`（PPT 演示文稿，保持现状）
- `WebAppCanvas`（Vue 交互式网页应用预览 / 元素点选 / 源码树 / 发布回滚，保持现状）
- **`FileArtifactCanvas`（新增）**：
  - 顶部显示本会话已生成的文件产物切换下拉/标签 + 文件名/大小 + 「下载原文件」按钮；
  - 内置轻预览渲染器：
    - 安全栅格图（`png` / `jpg` / `jpeg` / `webp` / `gif`）：直连 `/api/artifacts/{id}/raw` 自适应缩放预览；
    - SVG（`.svg`）：以源码或受限 `<img>` / 沙箱预览，禁止同域直接脚本执行；
    - Markdown（`.md`）：安全渲染排版；
    - CSV / TSV：轻量前端表格预览（前 500 行分页防卡顿）；
    - PDF（`.pdf`）：内嵌 `<iframe src="/api/artifacts/{id}/raw">` 浏览器原生预览；
    - 文本 / JSON / Python / JS / HTML 代码：语法高亮只读展示（HTML 严格使用 `<iframe sandbox="" :srcdoc="...">` 防 XSS）；
    - 其他二进制格式（`.xlsx` / `.docx` / `.zip`）：展示结构化元信息卡片 + 一键下载。
- **后端文件读取鉴权端点（避开 `/content` 冲突）**：保留现有 `GET /api/artifacts/{id}/content` 给 PPT JSON 不动；在 [ArtifactController.java](../../src/main/java/com/mcc/webagent/controller/ArtifactController.java) 新增 **`GET /api/artifacts/{id}/raw`**（校验当前登录用户 `userId == artifact.userId`，仅安全栅格图与 PDF 设置 `Content-Disposition: inline`，其余包括 HTML/SVG 强制 `attachment` 或严格 `Content-Security-Policy: sandbox` + `X-Content-Type-Options: nosniff` 防同域 XSS）。

### 5.3 管理员 Skill 管理页面

面向 `ADMIN` 角色新增「技能管理（Skills）」设置面板：
- 列表展示所有 PG 中的 Skill（名称、简介、来源、启停开关、安全扫描状态、更新时间）；
- 支持「新建 / 编辑 Skill」（在线编辑 `SKILL.md` 及增删 `scripts/`、`references/` 文件）；
- 支持「从 GitHub 导入」弹窗（输入仓库 URL、分支、是否覆盖，导入后直观展示 `SkillSecurityScanner` 扫描结果与入库清单）。

---

## 6. 核心文件变更清单

| 模块 | 操作 | 路径 | 说明 |
| :--- | :---: | :--- | :--- |
| Maven | 修改 | `pom.xml` | 新增 `agentscope-extensions-skill-postgresql-repository` 与 `agentscope-extensions-skill-git-repository` |
| Schema | 修改 | `docs/schema.sql` | 新增 `agentscope_skills` / `agentscope_skill_resources` DDL + `web_app -> task` 迁移 SQL |
| 镜像 | 修改 | `builder-image/Dockerfile` | 预装轻量高频 Python 包 + 中文字体，镜像升级为 `webagent/task-sandbox:v1` |
| 自动装配 | 修改 | `src/main/java/com/mcc/autoconfigure/AgentScopeAutoConfiguration.java` | 注册只读与管理用 `PostgresSkillRepository` Bean |
| 配置 | 修改 | `src/main/java/com/mcc/webagent/config/WebAgentProperties.java` | 新增 `Skill` 配置块；`Sandbox.network` 默认 `"none"` |
| 枚举 | 修改 | `AgentModeEnum.java` / `SandboxProfileEnum.java` / `ArtifactKindEnum.java` / `ChannelTaskEventTypeEnum.java` | `WEB_APP -> TASK`、`SandboxProfileEnum.TASK`、新增 `WORKSPACE_FILE`、`FILES_READY` |
| Skill 管理 | 新增 | `SkillController` / `SkillService(Impl)` / `SkillRepositoryManager` / `SkillSummaryProvider` / `EnabledSkillRepositoryDecorator` | 平台 Skill CRUD（`/api/skills/**`）、GitHub 导入、`SkillSecurityScanner` 门禁、轻摘要缓存 |
| 沙箱与工具 | 修改/新增 | `StdinDockerSandbox.java` / `SandboxSpecFactory.java` / `TaskFilesystemTools.java` / `InitWebAppTool.java` / `StageWebPreviewTool.java` / `PublishWorkspaceFilesTool.java` / `TaskCircuitBreakerMiddleware.java` | tar 支持文件权限位、快照与源码打包共享排除清单、3 个确定性轻量工具、`uploads/` 与 `.skills-cache/` 只读保护 |
| Task 运行时 | 新增/删除 | 新增 `TaskModeHandler.java` + `LazyTaskSandboxSession.java` + `LazySandboxFilesystem.java`；下线 `WebAppModeHandler.java` / `BuildAndPreviewSiteTool.java` / `WebBuilderService(Impl)` / `BuilderCircuitBreakerMiddleware.java` | 单层 Lazy 沙箱 Agent + 每轮隔离 Scratch 目录 + `RoutedSandboxFilesystem` 长期记忆共存 + 渐进式 Vue 提示词 |
| IM 路由交付 | 修改 | `ChannelRouter.java` / `ChannelIngressServiceImpl.java` / `TaskDeliveryStrategy.java`（替 `WebAppDeliveryStrategy`） / `ChannelTaskInspectTool.java` / `TurnPersistenceManager.java` | `/task`、Skill 摘要注入 Slow Path、`WORKSPACE_FILE` 回传与 L2 详情查询、孤儿 `channel_task` 重启修复 |
| 产物接口 | 修改 | `ArtifactController.java` / `ArtifactService(Impl)` / `ConversationDetailVO.java` | 新增 `GET /api/artifacts/{id}/raw` 鉴权流式预览（保留 `/content`）、放行 `WORKSPACE_FILE` 公开签名下载、`ConversationDetailVO` 增 `workspaceFiles` |
| 权限拦截 | 新增 | `AdminRoleInterceptor.java` / `WebMvcConfig.java` | `/api/admin/**` 与 `/api/skills/**`（排除 `/api/skills/available`）实时 `ADMIN` 角色守卫 |
| 前端 | 修改/新增 | `Composer.vue` / `ArtifactCanvas.vue` / 新增 `FileArtifactCanvas.vue` / `SkillManagerModal.vue` / `stores/*` | `Chat \| Task \| PPT` 切换、文件预览画布、Skill 管理台 |

---

## 7. 分阶段实施检查表与验证矩阵

### 7.1 执行任务 Checklist

- [x] **Phase 1：Skill 仓库与镜像底座**
  - [x] 引入 Maven 依赖并验证 `mvn test-compile` 通过
  - [x] 更新 `docs/schema.sql`（官方两张 Skill 表 + `web_app -> task` 迁移脚本）
  - [x] 配置 `AgentScopeAutoConfiguration`（2 Bean：`skillRepository` + `@Primary enabledSkillRepository`）+ `WebAgentProperties` + `EnabledSkillRepositoryDecorator`
  - [x] 实现 `SkillRepositoryManager` + `SkillServiceImpl` + `SkillController`（`/api/skills/**`，含 `GitSkillRepository` 导入与 `SkillSecurityScanner` 门禁）及单元测试
  - [x] 升级 `builder-image/Dockerfile`（预装高频科学计算/文档 Python 库 + 中文字体，支持 `--network=none` 运行）

- [x] **Phase 2：单层 Task 沙箱 Agent 重构**
  - [x] 升级 `StdinDockerSandbox`（tar 文件权限位 + 共享 `SNAPSHOT_EXCLUDES`）与 `SandboxSpecFactory`（`SandboxProfileEnum.TASK` + 默认 `network=none`）
  - [x] 重构 `BuilderFilesystemTools` → `TaskFilesystemTools`（动态骨架锁 + `.skills-cache/` / `uploads/` 只读保护 + 移除冗余 `run_build`）
  - [x] 实现 3 个确定性工具：`InitWebAppTool`（含 `siteId` 懒创建、历史 `src.tar.gz` 还原与按需返回 `VUE_SCAFFOLD_GUIDE`）、`StageWebPreviewTool`、`PublishWorkspaceFilesTool`
  - [x] 实现 `TaskModeHandler` + `LazyTaskSandboxSession` + `LazySandboxFilesystem`（Lazy 启停、每轮隔离 Scratch 目录、复用 `HarnessAgentExecutor`、`RoutedSandboxFilesystem` 长期记忆路由、群聊四禁隔离、渐进式 Vue 提示词）
  - [x] 清理废弃的 `WebAppModeHandler` / `BuildAndPreviewSiteTool` / `WebBuilderServiceImpl` / `BuilderCircuitBreakerMiddleware` / `ModelSlotEnum.BUILDER` / `EventSourceEnum.WEB_BUILDER`，补齐全套单元测试

- [x] **Phase 3：IM SuperAgent 适配与重命名**
  - [x] 全链路切换 `AgentModeEnum.TASK`、`siteId` 懒绑定与 `/task` 指令
  - [x] `ChannelRouter` 注入 `SkillSummaryProvider` 轻量摘要，补齐 Router 单测（闲聊进 `CHAT`、命中 Skill 进 `TASK`、做 PPT 进 `PPT`）
  - [x] 升级 `WebAppDeliveryStrategy` → `TaskDeliveryStrategy`（支持 `WEB_APP` 与 `WORKSPACE_FILE` 双产物回传），升级 `ChannelTaskInspectTool` 输出 `workspaceFiles`
  - [x] 修复 `TurnPersistenceManager.reconcileOrphanTurns()` 对遗留 `channel_task(status='RUNNING')` 的重启收敛并补单测

- [x] **Phase 4：Web 前端与端到端联调**
  - [x] 新增 `GET /api/artifacts/{id}/raw` 鉴权流式预览下载接口（保留 `/content` 给 PPT JSON）
  - [x] 前端切换 `Chat | Task | PPT`，新增 `FileArtifactCanvas.vue` 与 `SkillManagerModal.vue`
  - [x] 更新 `docs/agent-architecture.md` 同步反映 v0.7.0 架构实态

### 7.2 端到端验收场景矩阵

| # | 验收场景 | 预期结果 |
| :-: | :--- | :--- |
| 1 | 管理员从 GitHub 导入一个含 `SKILL.md` + `scripts/analyze.py` 的测试 Skill | `SkillSecurityScanner` 扫描通过，成功写入 `agentscope_skills` 与 `agentscope_skill_resources`；后台开关下架后 Task Agent 立即不可见 |
| 2 | Web 端 `Task` 模式触发上述 Python Skill 分析数据并生成中文折线图 PNG + CSV | 全程 `--network=none` 容器内执行成功；调用 `publish_workspace_files` 后消息流出现文件卡片，点击右侧 `FileArtifactCanvas` 清晰预览中文图表与表格，支持下载；数据库**未生成多余 `site` 空记录** |
| 3 | 同一 `Task` 会话接着说「把刚才的分析结果做成一个交互式 Vue 数据看板」 | Agent 调用 `init_web_app` 懒创建 `site`、编写 Vue 页面并调 `stage_web_preview`；右侧画布无缝切至 `WebAppCanvas` 预览应用，支持可视化点选修改与一键发布 |
| 4 | `Task` 会话跨轮记忆与群聊隔离验证 | Web/DM 下 Task Agent 能读写 `MEMORY.md`（与 Chat/PPT 共享），且容器快照不含 `MEMORY.md`；IM 群聊触发 Task 时物理四禁隔离生效，不泄露群主记忆 |
| 5 | IM（飞书 / QQ）自然语言触发 Skill 与纯闲聊分流 | 说「解释一下什么是快速排序」留在轻量 `CHAT` 主干（0 容器启动）；说「用数据分析技能帮我统计这组数据并出图」由 Slow Path 命中 Skill 路由至 `TASK` 分支，完成后将图片/文件直传回聊天窗口 |
| 6 | 历史 `web_app` 会话刷库迁移后继续迭代 | 执行迁移 SQL 后打开历史会话显示为 `Task`，发送修改需求能自动从 MinIO 还原历史 `src.tar.gz` 并迭代生成新版本 `v(n+1)` |

---

## 8. 参考资料与官方引用链接

本方案中所有 AgentScope Java `2.x` 接口、表结构、沙箱投影机制及多仓库叠加规范，均核对自以下官方来源及项目本地 `2.0.5` JAR 字节码：

1. **AgentScope Java · Harness Skill 官方指南（`skillRepository` / `MarketplaceStager` / 渐进式披露）**  
   - 官方文档（中文）：https://java.agentscope.io/zh/docs/harness/skill  
   - 官方文档（英文）：https://java.agentscope.io/docs/harness/skill  
   - GitHub 源码文档：https://github.com/agentscope-ai/agentscope-java/blob/main/docs/v2/en/docs/harness/skill.md
2. **AgentScope Java · PostgreSQL Skill Repository 集成与官方建表 DDL（`PostgresSkillRepository`）**  
   - GitHub 源码文档：https://github.com/agentscope-ai/agentscope-java/blob/main/docs/v2/en/integration/skill/postgresql-repository.md
3. **AgentScope Java · Git Skill Repository 集成指南（`GitSkillRepository` / JGit / `autoSync` / `sync()`）**  
   - GitHub 源码文档：https://github.com/agentscope-ai/agentscope-java/blob/main/docs/v2/en/integration/skill/git-repository.md
4. **AgentScope Java · Harness Filesystem 与 Docker 沙箱规格（`DockerFilesystemSpec` / `workspaceProjectionEnabled` / `IsolationScope.SESSION`）**  
   - Filesystem 文档：https://github.com/agentscope-ai/agentscope-java/blob/main/docs/v2/en/docs/harness/filesystem.md  
   - Workspace 文档：https://github.com/agentscope-ai/agentscope-java/blob/main/docs/v2/en/docs/harness/workspace.md
5. **AgentScope Java · 工具与 Skill 注册及多仓库优先级覆盖规范（`DynamicSkillMiddleware` / `AgentSkillRepository`）**  
   - Building Blocks（Tool & Skill）：https://github.com/agentscope-ai/agentscope-java/blob/main/docs/v2/en/docs/building-blocks/tool.md  
   - 生产实践指南（只读分发 `writeable(false)` 与多仓库组合）：https://github.com/agentscope-ai/agentscope-java/blob/main/docs/v2/en/docs/others/going-to-production.md
6. **AgentScope Java · 基于 `DockerFilesystemSpec` 构建 Coding Agent 实战博客**  
   - 官方博客：https://github.com/agentscope-ai/agentscope-java/blob/main/docs/v2/en/blogs/agentscope-v2-coding-agent.md
7. **AgentScope Java · Durable Runtime 演进参考（v2.1.0-beta2，供未来升级异步任务队列与 Brain-Hands 架构参考）**  
   - 官方文档（中文）：https://java.agentscope.io/v2.1.0-beta2/zh/docs/durable/index
8. **AgentScope Java 官方代码仓库**  
   - GitHub 主页：https://github.com/agentscope-ai/agentscope-java
