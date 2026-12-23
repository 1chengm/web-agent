# Epsilon（web-agent）系统架构设计文档（v5.0 · 当前代码实态版）

> **对应代码版本**：`v0.10.0`（2026-12-23）  
> **线上地址**：`https://www.epsilon.beauty`（兜底 IP：`http://118.24.57.135`）  
> **代码仓库**：`https://cnb.cool/1chengm/web-agent`  
> **关联文档**：[文档总目录](README.md) · [认证、RBAC、邮件与 OAuth 专题](auth-rbac-oauth.md) · [PostgreSQL Schema](schema.sql) · [CNB CI/CD 部署指南](deploy/cicd.md)

---

## 1. 产品定位与三大已落地模式

**Epsilon（伊普西隆，项目名 `web-agent`）** 是一个面向创作、数据分析与构建的多模式 AI 工作台，采用**模式绑定会话 + 右侧多态画布 + 跨模式共享用户长期记忆 + 平台级 Skill 技能仓库**的产品架构。

当前已完整落地三大核心模式（`AgentModeRegistry` 插件式注册），并预留 `deep_research` 扩展点：

| 模式 (`mode`) | 后端 Handler (`agent/mode/`) | 能力边界 | 沙箱 / 引擎 | 右侧画布 (`Canvas`) | 状态 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **`chat`**（默认） | `ChatModeHandler` | 深度多轮对话、用户级共享长期记忆、可选 `WebFetchAgentTool` 网页只读抓取；**物理剥离所有沙箱/技能执行工具** | 无沙箱 | 不展开 | **已上线** |
| **`task`**（原 `web_app` 升级） | `TaskModeHandler` | 单层通用沙箱工作模式：支持 Vue 3 + Vite + Tailwind 网页构建、Python 数据分析/制图/文档报告（PDF/DOCX/CSV/XLSX/Markdown）、Web & IM 双向文件收发、平台 Skill 动态挂载；通过原生 `ToolsConfig` 精准禁用内置 `write_file`、保留其余 `FilesystemTool` + `execute` + 5 个无状态 `@Component AgentTool`（`write_files` / `init_web_app` / `stage_web_preview` / `publish_workspace_files` / `web_fetch`） | `HarnessAgentExecutor` 统一缓存 `dm`/`group` 双 `HarnessAgent` + AgentScope 原生 `.filesystem(SandboxFilesystemSpec)` 与 `RuntimeContext(AbstractFilesystem)` + 官方 `OssSnapshotSpec` 快照 + `strategy/sandbox/` 双引擎策略（本地 Docker 1C/1GB `StdinDockerSandbox` / 阿里云 AgentRun MicroVM）+ `SandboxSlotQuota` | `ArtifactCanvas`（`WebAppCanvas` 网页预览/可视化点选/源码只读/发布回滚 + `FileArtifactCanvas` 多文件在线预览与下载，双产物共存时顶部一键切换） | **已上线** |
| **`ppt`** | `PptModeHandler` | 参考文档上传解析（PDF / DOCX / TXT / MD）、大纲共创、多页并发生成、`qwen-image-3.0-pro` 并发配图、主题实时切换、单页画布微调、Apache POI 原生 `.pptx` 导出 | `processor/ppt/*` 责任链流水线 + `strategy/ppt/*` 渲染与导出策略（无 Docker 依赖） | `ArtifactCanvas`（`PptCanvas`：大纲编辑 / 幻灯片分页预览与交互编辑 / 主题切换 / `.pptx` 下载） | **已上线** |
| `deep_research` | 预留 | Plan Mode + 并行 Subagent + 流式引用报告 | 无沙箱（SSRF 防护抓取） | 复用 `artifact_update` 协议 | **规划中** |

### 跨模式协作机制
- **一键派生（Fork）**：`POST /api/chat/conversations/{id}/fork` 支持 `chat` / `ppt` 会话分叉（`task` 模式因绑定容器工作区快照与产物状态，后端返回 `400` 拒绝分叉且前端隐藏分叉菜单）；
- **模式升格（Promote）**：`POST /api/chat/conversations/{id}/promote` 支持从 `chat` 升格至 `task` 或 `ppt`；
- **编辑重发（Edit-Last）**：`POST /api/chat/turns/edit-last` 支持编辑最近一轮提问并重新生成（`task` 模式在编辑框轻提示仅回滚对话上下文、不回滚沙箱文件）；
- **跨模式长期记忆共享**：`SharedUserMemoryStore` 将用户级 `MEMORY.md` 与按日归档记忆（`memory/YYYY-MM-DD.md`）归一化到统一用户命名空间，在 `chat` / `task` / `ppt` 全模式共享（`task` 模式常驻缓存 `dm`/`group` 两个 `HarnessAgent` 实例：`dm` 通过原生 `.filesystemRoute("MEMORY.md" / "memory/")` 路由记忆，`group` 物理四禁彻底隔离）。

---

## 2. 总体运行时拓扑

```mermaid
flowchart TD
    Browser["浏览器（Vue 3 + Pinia + Tailwind v4 SPA）"]
    IM["飞书开放平台 / QQ 开放平台机器人（纯出站长连接 WS，零 Webhook 暴露）"]
    Nginx["Frontend Nginx（80/443 HTTPS + 1Panel 证书 + SSE 无缓冲 + 静态站 CSP）"]
    Authz["Spring /internal/site-authz（无状态 Cookie JWT 校验）"]
    API["Spring Boot 4.1.1 / Java 21（统一无状态 JWT + HttpOnly Cookie）"]
    Gw["IM 入站网关 channel/gateway/* + Fast/Slow Router + ChannelIngressService"]
    ChannelStrat["IM 出站策略 strategy/channel/*（Feishu / QQ Bot / 预留 Telegram）"]
    ACL["防腐层 rpc/http/*（GitHub / QQ 互联 / Feishu Bot / QQ Bot / Resend / SSRF 安全头像拉取）"]
    Mail["邮件策略 strategy/mail/*（SMTP 阿里云邮件推送 / Resend / Console）"]
    OAuth["OAuth 策略 strategy/oauth/*（GitHub / QQ 互联）"]
    Registry["AgentModeRegistry（chat / task / ppt）"]
    Skills["LazyPostgresSkillRepository(skillRepository) + EnabledSkillRepositoryDecorator(enabledSkillRepository) + GitSkillRepository + SkillSecurityScanner"]
    PptPipe["PPT 责任链流水线 processor/ppt/* + Apache POI / Qwen-Image"]
    Sandbox["双引擎原生沙箱（Docker StdinDockerSandbox / 阿里云 AgentRun BoundedAgentRunSandbox + SandboxSlotQuota）"]
    Publish["PublishService & ArtifactManager（纯 Java 校验 + OSS/MinIO 归档 + 原子 current 软链）"]
    PG[("PostgreSQL 15+（18 张业务/RBAC/渠道表 + AgentScope JDBC/Skill 官方表）")]
    Redis[("Redis（共 9 个 Key：SSE 流 + 全局沙箱槽位 Hash + 邮箱验证码 4 Key + OAuth state + IM 绑定码 & 群小时 Hash 限流）")]
    MinIO[("阿里云 OSS / 本地 MinIO（头像 / dist+src / PPTX / 附件预签名直拉 / 工作区文件 / 官方 OssSnapshotSpec 沙箱快照）")]
    Disk[("/data/sites/{uid}/{siteId}/v{n} + current 原子软链")]

    Browser -->|"REST / SSE（Bearer 或 HttpOnly Cookie）"| Nginx --> API
    IM <-->|"双向出站长连接 WS（含文件/图片收发）"| Gw --> API
    Browser -->|"/sites-preview/{uid}/{siteId}/v{n}/ & /sites/{uid}/{siteId}/"| Nginx
    Nginx -->|"auth_request /_authz"| Authz
    Nginx -->|"静态托管（root /data）"| Disk

    API --> OAuth --> ACL
    API --> Mail --> ACL
    API --> ChannelStrat --> ACL
    API --> Registry
    Registry -->|"chat / task"| PG
    Registry -->|"task 技能目录"| Skills --> PG
    Registry -->|"ppt"| PptPipe --> MinIO
    Registry -->|"task 单轮懒启动"| Sandbox
    Sandbox -->|"只读提取 dist+src / 工作区文件"| Publish
    Publish --> MinIO
    Publish --> Disk
    API --> Redis
```

---

## 3. 后端分层架构与编码规约（对齐阿里巴巴 Java 开发手册）

自 `v0.4.1` 架构重构起，后端严格遵守清晰的分层边界、最小原子职责与统一编码规约：

### 3.1 分层职责与依赖方向

```text
Controller / channel/gateway/  ──▶  Service (接口 + impl)  ──▶  Manager  ──▶  Mapper (MyBatis-Plus)
                                         │    │                    │
                                         │    ├──▶ Strategy (+ Executor) ──▶ RPC/HTTP 防腐层 (rpc/http/*)
                                         │    └──▶ Processor (Pipeline 责任链)
                                         └──▶ Agent Harness (agent/*)
```

- **`controller/`（纯薄 REST 入口）**：仅做参数接收、IP/Cookie 提取、调用 Service 与封装统一 `Result<T>`。全项目统一使用 `GET` / `POST` 语义，禁止直接操作 Mapper 或拼接业务逻辑。
- **`channel/`（IM 入站长连接网关、统一路由器与纯工具）**：
  - `channel/gateway/`（与 `controller/` 同级）：公共基类 `AbstractChannelWsGateway`（统一 `SmartLifecycle` 启停与 `dispatchAsync`）、`FeishuWsGateway`（飞书官方 `oapi-sdk` 长连接 WS，支持 `text` / `file` / `image` 入站解析）、`QqWsGateway`（QQ 开放平台 WebSocket Gateway 状态机，支持 `attachments` 入站解析），纯出站建连（零 Webhook 暴露），经有界 `channelExecutor` 异步调用 `ChannelIngressService`；
  - `channel/router/`：唯一统一路由器 `ChannelRouter` + 不可变决策 `ChannelRouteDecision`（0ms 扁平一级指令 `/bind` / `/help` / `/new` / `/tasks` / `/ppt` / `/task` / `/publish` / `/stop`（已移除 `/web`）、显式 `#编号`（仅对 `PREVIEW/PUBLISHED` 站点类 `TASK` 触发 `#编号 发布` 防误重建；`#编号 关闭/停止` 直通打断）、唯一近期 `OUTLINE_DRAFT` 精确确认词 + Slow Path 轻量非思考 LLM 分类，动态注入 `<available_skills>` 与 `<attached_files>`，严禁依赖 `service.*` 或 `mapper.*`）；
  - `channel/util/`：`GroupSpeakerLabelUtils`（3 级降级群聊发言人标签与防注入清洗）、`PptOutlineFormatter`（权威大纲 IM 格式化器）、`ChannelContextFormatter`（主干近期原文 `<channel_recent_context>`、增量 `<recent_trunk_delta>`、主干任务账本 `<recent_channel_tasks>` 与用户/Router 视图渲染纯工具类）。
- **`service/` & `service/impl/`（业务编排与事务边界）**：负责完整用例编排、事务管理（`@Transactional`）、跨 Manager / Strategy / ACL 协作（含 `ChannelBindServiceImpl`、SuperAgent 主干-分支编排总控 `ChannelIngressServiceImpl` 与产物交付协作者 `ChannelTaskDeliveryHelper`）。
- **`manager/`（通用数据与底层能力沉淀）**：封装跨 Service 复用的数据库读写、对象存储、文档解析与 Agent 状态操作（含 `ChannelBindingManager`、`ChannelTaskManager`、`AgentStateManager`）。**铁律：Manager 层严禁反向依赖 Service 层**。
- **`rpc/http/`（外部 HTTP 防腐层 ACL）**：彻底隔离第三方 HTTP 端点、请求头、JSON/JSONP/表单编解码与协议错误处理，不向 Service/Strategy 泄漏第三方协议细节，**严禁依赖任何 `service.*`**。当前包含：
  - `GitHubOAuthHttpClient`：GitHub OAuth 2.0 授权跳转、换 Token、拉用户与主验证邮箱；
  - `QqOAuthHttpClient`：QQ 互联 OAuth 2.0 授权跳转、换 Token（兼容 JSON/JSONP/表单）、`openid`/`unionid` 拉取与 `get_user_info`；
  - `FeishuBotHttpClient`：飞书开放平台出站消息回复、`im/v1/files` 文件直传与 `bot/v3/info` 查询；
  - `QqBotHttpClient`：QQ 机器人 OpenAPI v2 `getAppAccessToken`（JVM 内存缓存 + 401 自动失效刷新）、`GET /gateway`（`Authorization: QQBot <token>`）、复用 `ExpiringCache<AtomicInteger>` 递增 `msg_seq`（TTL 10 分钟、容量 10,000）、单聊/群聊消息与富媒体 `file_type=4` 上传（公网 HTTPS 优先走 `url`；被动回复 `msg_id` 超 5 分钟返回非 2xx 时自动剥离 `msg_id`/`msg_seq` 降级为主动消息重试 1 次）；
  - `ResendMailHttpClient`：Resend HTTP API 邮件发送；
  - `ExternalAvatarHttpClient`：严格 HTTPS + 公网 DNS/IP 防 SSRF + 手控重定向 + 5MB 上限的外链头像下载。
- **`strategy/`（策略模式 + Executor 路由）**：以统一策略接口 + 自动装配的执行器消除 `if-else` 分支：
  - `strategy/channel/`：`ChannelAdapterStrategy` + `ChannelAdapterExecutor`（`FeishuChannelStrategy`、`QqBotChannelStrategy`，枚举预留 `TELEGRAM` 扩展位）
  - `strategy/oauth/`：`OAuthProviderStrategy` + `OAuthProviderExecutor`（`GitHubOAuthProviderStrategy`、`QqOAuthProviderStrategy`）
  - `strategy/mail/`：`MailSenderStrategy` + `MailSenderExecutor`（`SmtpMailSenderStrategy`、`ResendMailSenderStrategy`、`ConsoleMailSenderStrategy`）
  - `strategy/sandbox/`：`SandboxProviderStrategy` + `SandboxProviderExecutor`（`DockerSandboxStrategy`、`AgentRunSandboxStrategy`，按 `webagent.sandbox.provider` 一键切换，后续扩展 E2B/OpenSandbox 零修改编排层）
  - `strategy/site/`：`SiteLinkStrategy`（`LinuxAtomicSymlinkStrategy`、`WindowsCopyLinkStrategy`）
  - `strategy/ppt/block/`：`PptBlockRenderStrategy` + `PptBlockRenderExecutor`（Text / Bullets / Table / Chart / Kpi / Callout / Timeline / Image 8 类块渲染器）
  - `strategy/ppt/image/`：`PptImageStrategy` + `PptImageStrategyExecutor`（`QwenImageStrategy`；关闭开关或指定 `placeholder` 时由执行器直接返回空走矢量占位）
- **`processor/`（责任链 / 流水线模式）**：通用 `PipelineProcessor` / `ProcessorExecution` / `ProcessorOrdered` 框架，当前承载 `processor/ppt/*`（大纲生成 → 并发分页生成 → 并发配图解析 → 主题切换 → 画布单页微调 → Agent 单页重写 → `PptRenderExportProcessor` / `PoiPptxRenderer` 原生 POI 导出）。
- **`model/`（清晰的数据对象分层）**：
  - `model/request/`：Controller 外部 HTTP 入参对象（`*Request`）
  - `model/param/`：Service / Strategy / RPC 多参数方法（超过 2 个参数）封装对象（`*Param`）
  - `model/dto/`：跨层业务传输对象（`*DTO`，如 `UserCreateDTO`、`UserUpdateDTO`、`OAuthUserProfileDTO`、`OAuthStateDTO`、`MailMessageDTO`）
  - `model/po/`：数据库表持久化实体（`*PO`）
  - `model/vo/`：前端展示视图对象（`*VO`）

### 3.2 强制编码规约（已全库落地校验）
1. **100% 构造器注入（零 `@Autowired`）**：`src/main/java` 下严格禁止字段/构造器 `@Autowired` 与手写 DI 构造器，统一使用 Lombok `@RequiredArgsConstructor`（配合项目根目录 `lombok.config` 自动复制 `@Qualifier` 注解到构造器参数）。
2. **标准 CRUD 命名**：Manager 与 Service 内部原子数据方法统一使用 `find*` / `get*` / `list*` / `count*` / `insert*` / `update*` / `delete*` 前缀；禁止定义单字段更新的 `touch*` 方法或非标准的 `require*` / `load*` 命名，统一通过 `UserUpdateDTO` 走通用 `updateUser(...)`。
3. **对象属性拷贝**：PO ↔ DTO ↔ VO 转换优先使用 `BeanCopyUtils.copy`，避免冗长手工逐字段 setter 拼接。
4. **审计时间自动填充（严禁透传 `OffsetDateTime now`）**：通过 MyBatis-Plus `AuditMetaObjectHandler` + `@TableField(fill = FieldFill.INSERT / INSERT_UPDATE)` 与底层原子写方法自动填充 `createdAt` / `updatedAt`，严禁在 Service/Manager 方法签名中透传 `now` / `finishedAt` 时间戳参数。
5. **共享外部 HTTP Bean 与有界线程池统一管理**：外部 HTTP 请求复用 `ExternalHttpClientConfig` 提供的 `externalHttpClient`（JDK 21 `HttpClient`）、`externalRestClient`（Spring `RestClient`）与 `externalOkHttpClient`（OkHttp 5.5.1 长连接客户端）；所有异步与调度线程池在 `AsyncConfig`（`turnExecutor`、`sseHeartbeatScheduler`、`channelExecutor`、`channelHeartbeatScheduler`）中显式通过 `ThreadPoolExecutor` / `ScheduledThreadPoolExecutor` + 有界队列 + 具名守护 `ThreadFactory` 创建，严禁使用 `Executors.new*`。

#### 本期踩坑沉淀与防耦合注意事项
6. **MyBatis-Plus 统一 Wrapper 与实体补丁更新**：每个 Manager 收口唯一 `buildQueryWrapper` / `buildUpdateWhere`，优先使用 `Wrappers.lambdaQuery().eq(cond, ...)` 链式条件与 `mapper.update(patchEntity, where)`（利用默认 `FieldStrategy.NOT_NULL` + `BeanCopyUtils.copy` + `hasNonNullProperty`），禁止跨领域直连他表 `Mapper` 或到处手写重复判空拼接。
7. **DTO 纯净、声明式校验与防过度拆分**：
   - DTO/Request 保持纯 POJO，严禁内嵌静态内部类、业务判断方法（如 `hasXxx()`）或校验分组接口（`groups`）；常规必填/格式校验统一用标准 `@NotBlank` / `@Pattern` + `@Valid`（由 `GlobalExceptionHandler` 兜底），避免在 Service 手写重复特判。
   - 拒绝空壳中转类与 `*Support` 杂烩类（如单键 TTL 缓存直接归口 Manager，Prompt 拼装回归 Router/Handler），防止出现 `Service -> Manager <-> Helper` 三角耦合。
   - 消除 Bean 魔法字符串 `@Qualifier`：多实现优先按具体类型 Bean + `@Primary` 接口做类型安全注入。
8. **用户上下文边界（单入口隐式 vs 多入口显式）**：仅面向 HTTP 同步请求的 Service 在内部直接调用 `UserContextUtils.requireUserId()`，不再在 Controller 逐个提取透传；被 IM 异步网关或异步线程池复用的 Service 必须显式传 `userId`，严禁跨线程隐式依赖 `ThreadLocal`。
9. **RESTful 契约规范（GET / POST 体系）**：集合资源统一用复数名词（`/api/ppt-decks`、`/api/skills`、`/api/sites`），主键路径段统一命名 `{id}`；禁止用可变业务字段（如 `{name}`）放路径段与固定路由冲突，禁止 `by-xxx` 等 RPC 动词路径；写操作优先传参数化对象（如 `SkillDTO`），保证后续扩展 `id` 或多租户字段零改 URL。
10. **高内聚门面、回归框架原生与零透传**：
    - 模型槽位降级（`ModelFactory`）、临时目录递归清理与 MIME 识别（`ArtifactFileUtils`）等横切能力保持唯一真源，严禁多处复制粘贴；
    - 优先复用框架原生生命周期与工具能力（如 AgentScope 原生 `.filesystem(SandboxFilesystemSpec)`、`RuntimeContext` 原生注入 `AbstractFilesystem`、`ToolsConfig` 精准裁剪 `write_file`、`OssSnapshotSpec` 官方 OSS 快照），禁止重复手写沙箱状态机、禁止跨层透传默认存储桶配置（统一收口于 `ObjectStorageManager.defaultBucket()`）；
    - 废弃枚举、老版本迁移兼容与重复端点确认下线后即刻彻底清理，避免死代码腐化架构。

---

## 4. 认证、RBAC 权限、邮件与 OAuth 2.0 架构概览

> 完整表结构、状态机、风控规则与第三方平台接入指南见专题文档：[认证、RBAC、邮件与 OAuth 2.0 设计与运维手册](auth-rbac-oauth.md)。

### 4.1 认证体系核心设计
- **6 张核心表（替代原 `sys_user`）**：`users`、`roles`、`permissions`、`user_roles`、`role_permissions`、`user_oauth_identities`。默认初始化 `USER` / `ADMIN` 角色；Phase 1 保持普通 `USER` 角色拥有完整工作台能力，Phase 2 可零改表扩展细粒度 RBAC 权限校验。
- **纯无状态 JJWT 0.13.0**：`AuthTokenInterceptor` 拦截 `/api/**`（`WebMvcConfig` 显式放行公开认证、OAuth 与公开文件只读接口），支持 `Authorization: Bearer <JWT>` 与 `HttpOnly; SameSite=Lax` Cookie（`access_token`）双通道；`/internal/site-authz` 同样基于 Cookie 无状态验签校验 `currentUserId == pathUserId`。
- **密码安全**：`PasswordHashUtils` 采用 PBKDF2-HMAC-SHA256 + 随机盐存储（`pbkdf2_sha256$...`），支持无密码 OAuth 用户在个人中心补设初始密码、有密码用户校验原密码改密以及邮箱验证码找回密码。

### 4.2 邮箱验证码与品牌化模板
- **Redis 哈希 + Lua 原子脚本**：`EmailVerificationServiceImpl` 按 `(purpose, email)` 严格隔离 `REGISTER` / `LOGIN` / `RESET_PASSWORD` / `BIND_EMAIL` 四大场景；SHA-256 哈希落 Redis，单次校验原子消费，连续输错 5 次自动作废；60s 冷却锁 + 邮箱日限 20 次 + 真实客户端 IP 日限 60 次（`server.forward-headers-strategy: native` + `ClientIpUtils`），发信失败自动回滚冷却锁与验证码键。
- **可插拔发信策略**：`console`（本地控制台日志）、`smtp`（基于 `JavaMailSenderImpl`，生产对接阿里云邮件推送 `smtpdm.aliyun.com:465` SSL）、`resend`（经 `ResendMailHttpClient` 调用 Resend HTTP API）。
- **品牌化邮件模板**：`MailTemplateUtils` 渲染全邮件客户端兼容的表格内联 HTML（顶部 Epsilon 四色条 `#183153 / #0D6E76 / #EAB028 / #B53E24` + 128×128 高清 PNG 图标 `https://www.epsilon.beauty/epsilon-logo.png` + 场景胶囊 + 等宽验证码高亮卡片 + 官网链接与工作台入口）。

### 4.3 第三方 OAuth 2.0（GitHub + QQ 互联）
- **一次性 CSRF `state`**：32 字节安全随机令牌存 Redis（TTL 600s），回调通过 Lua `GET + DEL` 原子消费，严格区分 `LOGIN` 与 `BIND` 动作，并对 `redirect` 做相对路径白名单防开放重定向。
- **账号合并与防锁死**：
  - `LOGIN`：已绑定直接登录；未绑定且渠道返回**已验证主邮箱**（如 GitHub）且本地存在**已验证同邮箱**正常账号时自动合并绑定；否则静默注册（QQ 互联不返回邮箱，默认走静默注册）并通过 `ExternalAvatarHttpClient` 将外链头像 SSRF 安全转存至 MinIO；
  - `BIND`：严格校验当前登录会话 `currentUserId == state.userId`，仅更新绑定关系不下发新 Cookie；
  - `UNBIND`：逻辑删除 + 防锁死校验（若无已验证邮箱/手机号且无其他 OAuth 绑定则禁止解绑）。

---

## 5. AgentScope Harness、事件流与多模式执行

### 5.1 AgentScope 2.0.5 集成与模型槽位
- **官方持久化与 OSS 沙箱快照混搭**：通过 `AgentScopeAutoConfiguration` 以 `DistributedStore.builder()` 组合 `agentscope-extensions-jdbc:2.0.5`（PostgreSQL 承接 `agentStateStore`、`baseStore`、`sandboxExecutionGuard`）与官方 `agentscope-extensions-oss:2.0.5`（当 `webagent.storage.provider=oss` 时，自动将 `sandboxSnapshotSpec` 切至 `OssSnapshotSpec`，与业务对象存储复用同一 `OSS` 客户端 Bean；本地 `minio` 开发态自动回退 JDBC 快照）；
- **动态模型槽位与原生窗口元信息（`webagent.models.slots.*`）**：通过 `ModelFactory` 按槽位动态创建 DashScope 或 OpenAI 兼容客户端，并在构造期直接注入 `builder.contextWindowSize(...)`（零 `Model` 遥测装饰器）；当前配置 `chat` / `task` / `memory` / `ppt` / `router` / `compact` 六个槽位（`TaskModeHandler` 采用 `TASK -> CHAT` 回退链；`compact` 为可选压缩摘要槽位，未配时按 `compact -> memory -> chat` 自动降级并统一经 `NonThinkingModelDecorator` 强制禁用思考且流式剔除 `ThinkingBlock`，根除 `ConversationCompactor` 因思考块拒收摘要的死循环；`router` 专用于 IM Slow Path 非思考轻量意图路由）。
- **上下文压缩与按模式收紧长期记忆**：`HarnessAgentExecutor` 统一显式装配 `CompactionConfig`（关闭默认 50 条消息硬触发 `triggerMessages=0`，显式读取**主模型**原生 `contextWindow` 按 70% 动态推导 `triggerTokens`，如 1M 模型为 `700000`、128K 模型为 `89600`，搭配 `keepMessages=24`，兼顾多供应商模型切换与 Prompt Cache 保护）；`MemoryConfig` 按模式区分：`chat` 模式采用 `FlushTrigger.throttled(30m)` + 精简白名单 `MEMORY_FLUSH_PROMPT`（保留 `NO_REPLY` 哨兵），`task` / `ppt` 模式采用 `FlushTrigger.never()` 并关闭 `flushBeforeCompact`（仅靠显式 `memory_save` 按需记录用户偏好），防止沙箱排障流水账污染共享 `MEMORY.md`。
- **平台 Skill 仓库与安全治理（v0.7.0）**：
  - 集成 AgentScope 2.0.5 `agentscope-extensions-skill-postgresql-repository` 与 `agentscope-extensions-skill-git-repository`（`agentscope_skills` + `agentscope_skill_resources`），Spring 容器注册具体类型 `LazyPostgresSkillRepository`（供 `SkillRepositoryManager` 读写，零 `@Qualifier`）与 `@Primary AgentSkillRepository`（`EnabledSkillRepositoryDecorator`，运行时仅暴露 `enabled=true` 的 Skill）；
  - 领域层彻底去 `Admin` 前缀，统一收口于 `SkillController`（`/api/skills/**`，采用参数化 `SkillDTO` 与 `/detail`、`/save`、`/status`、`/delete`、`/import-git` 零路径冲突契约）+ `SkillService` / `SkillServiceImpl` + `SkillRepositoryManager`；`AdminRoleInterceptor` 当前守卫 `/api/admin/**` 与 `/api/skills/**`（显式排除 `/api/skills/available`），实时查库校验 `ADMIN` 角色，未来开放用户上传个人 Skill 时可直接按角色/归属权平滑演进；
  - `SkillServiceImpl` 提供 Skill CRUD、启停、以及 1 步式受控公开 HTTPS Git 仓库导入（白名单 `github.com` / `gitee.com` / `cnb.cool`，每次落库前均强制执行 `SkillSecurityScanner`：`SAFE` / `CAUTION` 入库并落盘 `scanVerdict`，`DANGEROUS` 硬拦截并返回结构化 `findings`），每次写操作自动失效 `SkillRepositoryManager` 内聚的已启用目录 TTL 缓存。
- **中间件（`agent/middleware/`）与事件溯源遥测（`agent/telemetry/`）**：
  - `TurnOptionsMiddleware`：透传单轮深度思考与联网搜索选项（Web 与 IM 全端默认均开启思考 + 联网搜索，IM Router 分类模型单独显式关闭）；
  - `ToolArgsCaptureMiddleware`：捕获工具调用参数用于审计与前端展示；
  - `TaskCircuitBreakerMiddleware`：Task 沙箱连续失败熔断保护（复用 `ToolOutputParser` 提取 `execute` 退出码，已清理旧 `BuilderCircuitBreakerMiddleware`）；
  - `RequestContextMiddleware`（`order = -100`，100% 无状态）：在最内层 `onModelCall` 原地增强原生 `ModelCallStartEvent.metadata`（写入 `RequestContextSnapshot`，零额外事件以保护 `CompactionMiddleware` 溢出紧急重试），结合 `ContextBreakdownEstimator`（覆盖 5 类 `ContentBlock` 与 `ToolSchema`）与纯事件状态机 `TurnTelemetryProjection`（活跃区间并集 `toolMs`、抗失真 TPS 采样门槛 `>= 50ms && >= 2 deltas`、`ChatUsage` 子集四桶拆分与实时增量 SSE `usage` 推帧）实现 1:1 对标 DeepSeek Harness 的上下文与用量观测；`ToolCallTracker` 基于原生 `TOOL_RESULT_START -> TOOL_RESULT_END` 精确计时并复用 `ToolOutputParser` 落库真实 `exitCode`。

### 5.2 Turn 与连接解耦（Redis Stream + SSE）
- `TurnServiceImpl` 专注轮次生命周期编排，内存运行态由包级 `ActiveTurnRegistry` 托管，产物终态提取收敛至 `TurnCompletionResult.fromBlocks(...)`，并通过内部 `TurnLaunchSpec` 消除长参数列表；
- `TurnEventServiceImpl` 作为轻量门面组合三个单一职责协作者：`TurnDeltaCoalescer`（40ms 增量微批合并）、`TurnEventStreamStore`（Redis Stream `MAXLEN ~ 20000` / TTL 1h 与内存降级）与 `TurnSseBroadcaster`（`Last-Event-ID` / `?after=` 断线补帧与 15s 心跳）；
- `POST /api/chat/turns/{id}/stop` 协作中断执行并落 `STOPPED` 终态；终态将聚合结构化 `blocks` 落库 `chat_message`，并由会话详情直接返回 `latestArtifact`（及 `ppt` 模式的完整 `ppt_deck`）实现刷新零丢失恢复。

### 5.3 原生托管双引擎 Task 沙箱、阿里云 OSS 统一存储与站点发布链（v0.8.x）
- **统一执行器缓存 + 双引擎纯策略切换**：`TaskModeHandler` 对齐 `ChatModeHandler` / `PptModeHandler`，仅负责拼装当轮输入、抢占 `SandboxSlotQuota` 与声明 `HarnessRunSpec`，全部 `("task", "dm")` / `("task", "group")` 实例缓存与流式执行统一收口至 `HarnessAgentExecutor.execute(...)`（群聊 `group` 物理四禁彻底隔离，`TaskCircuitBreakerMiddleware` 与 `SandboxUploadStagingMiddleware` 均完全无状态）；`strategy/sandbox/` 下 `DockerSandboxStrategy`（1C/1GB）与 `AgentRunSandboxStrategy`（阿里云 FC 3.0 MicroVM）由 AgentScope 原生托管生命周期，`SandboxSlotQuota`（Redis Hash `sandbox:slots` + Lua）按引擎管控全局并发配额。
- **Docker 与 AgentRun 统一阿里云 OSS 链路**：
  - 对象存储由 `ObjectStorageManager` 内聚 `defaultBucket()` 与懒建桶逻辑（业务层零存储配置耦合），支持 `oss`（`AliyunOssObjectStorageManager`）与 `minio`（`MinioObjectStorageManager`，兼容本地开发），对外公开访问统一经后端 `/api/files/view/{objectKey}` 代理；
  - 沙箱快照经官方 `OssSnapshotSpec` 统一落盘阿里云 OSS（标准未压缩 tar + `SandboxArchivePolicy` 排除清单 + 16MB 熔断），Docker 与 AgentRun 完全互通；
  - `SandboxUploadStagingMiddleware` 直接从框架原生 `RuntimeContext.get(AbstractFilesystem.class)` 获取沙箱文件系统，在 Docker 与 AgentRun 下统一优先经 5 分钟有效期 **OSS 预签名 URL 差量 `curl` 直拉 `uploads/`**（零后端 JVM 内存与带宽，无预签名或离线环境自动差量降级内存上传）；
  - `BoundedAgentRunSandboxClient` 针对 100+ 同 Host 并发显式调优 `OkHttpClient` 连接池与分发器（`maxRequests=256`、`maxRequestsPerHost=128`、`ConnectionPool=128`），仅对 JSON 响应执行嵌套 `data.status` 解包；底层分片传输抽离至 `AgentRunTransferSupport`。
- **高泛化领域提示词、策略级环境卡片与原生工具精准裁剪**：`TASK_SYSTEM_PROMPT` 聚焦通用结果导向执行纪律（统一工作区相对路径与 `scratch/`/`output/` 目录规范、优先 `write_files` 批量落盘、修正 `load_skill_through_path`、合并命令与够好即交付止损原则），并通过 `SandboxProviderStrategy#environmentGuide()` 按当前引擎（Docker vs AgentRun）动态拼装极简纯事实环境卡片（离线定制镜像配方位于 `deploy/agentrun/Dockerfile`，不纳入 CNB CI）；通过框架原生 `ToolsConfig` 精准禁用内置 `write_file`，保留原生 `read_file` / `edit_file` / `list_files` / `grep_files` / `glob_files` / `execute`；5 个自定义无状态 `@Component AgentTool`（`BatchWriteFilesTool` / `InitWebAppTool` / `StageWebPreviewTool` / `PublishWorkspaceFilesTool` / `WebFetchAgentTool`）显式装配、直接消费框架原生 `RuntimeContext.get(AbstractFilesystem.class)`（零自定义标记接口与手工文件系统注入）；`TaskCircuitBreakerMiddleware` 同步覆盖 `execute` 文本级非 0 退出码、网关 502 与超时异常的连续同类错误熔断。
- **安全二进制预览与多端交付（v0.8.8 画布焕新 + 纯前端 Office 三件套预览）**：鉴权路由 `GET /api/artifacts/{id}/raw`（仅安全光栅图与 PDF 允许 `inline`，HTML/SVG 及其他强制 `attachment` + `Content-Security-Policy: default-src 'none'; sandbox` + `X-Content-Type-Options: nosniff`）；前端右侧 `ArtifactCanvas` 升级为浮岛圆角画布壳 + 可拖拽分屏手柄（持久化宽度）+ 一键全屏模式 + 单行极简顶栏（CSS 容器查询自适应）、零 `v-html` 语法高亮（`highlight.js` 按需语言包）、可折叠多文件目录抽屉，以及按需懒加载拆包的纯前端 **Word（`docx-preview`）/ Excel（`xlsx` 多 Sheet 检索预览）/ PPTX（`pptx-preview` 连续与分页放映）** 在线预览；IM 无状态 HMAC 下载 `GET /api/artifacts/{id}/public-download/{filename}` 放行 `PPT_FILE + WORKSPACE_FILE`；`ConversationDetailVO.workspaceFiles` 与 `ChannelTaskInspectTool`（IM 主干 L2 深查）均返回完整文件产物清单，保障多端刷新与追问零丢失。

### 5.4 PPT 生成流水线（`processor/ppt/*` + `strategy/ppt/*`）
- **高内聚 PPT 领域模型与参考文档摄取**：静态内置主题与 Flex 预设收敛至纯只读资产类 `PptThemeCatalog`（零 Manager 冗余）；参考文档解析抽为纯无状态 `DocumentTextExtractor`（PDFBox 3.0.5 + POI 5.4.1 + Markdown/TXT），并由 `PptDeckManager.ingestSourceAttachments(...)` 统一组合 `ArtifactMapper` 与 MinIO 聚合调用；
- **大纲与并发分页及配图防拖死/竞态**：`PptOutlineGenerateProcessor` → `PptSlidesGenerateProcessor`（默认 6 页并发 + 自动单页修复）→ `PptImageResolveProcessor`（对接百炼 Token Plan `qwen-image-3.0-pro`，默认并发 `concurrency=4`、错峰 `stagger-delay-ms=500`、对齐 DashScope 官方默认读超时 `timeout-seconds=300`、关闭额外提示词扩写 `prompt-extend=false`、`imageGenRetryTemplate` 最多重试 1 次、Stage 3 配图总时长预算硬上限 `stage-timeout-seconds=600s`，超时优雅降级矢量占位进入 `.pptx` 导出；每张配图入 MinIO 后在 `slideCheckpointLock` 锁内原子回填 `imageUrl` → `saveSlidesCheckpoint` 增量落库 → 推 `slide_ready` SSE 帧，避免刷新丢图）；
- **实时编辑与导出**：支持前端大纲修改、单页内容微调（`PptCanvasSlideUpdateProcessor`）、Agent 指令重写单页（`PptAgentSlideRewriteProcessor`）、实时切换主题（`PptThemeSwitchProcessor`），并通过 `PoiPptxRenderer` + 8 类 `PptBlockRenderStrategy` 原生导出可编辑 `.pptx`；Web 与 IM 下载文件名统一由 `PptDeckManager.buildPptxFilename(...)` 生成可读中文/规范标题（彻底消除 `deck-{id}.pptx` 硬编码）。

### 5.5 IM 多渠道 SuperAgent Router 与主干-分支实时状态回流架构（v0.6.7）
- **零公网 Webhook 暴露、纯净出站策略、三态场景策略与终态交付策略**：
  - 飞书走官方 `oapi-sdk:2.8.2` 长连接 WS（`FeishuWsGateway`，Java 21 虚拟线程启动），QQ 走 OpenAPI v2 WebSocket Gateway 状态机（`QqWsGateway`），均继承 `AbstractChannelWsGateway` 纯出站建连；`ChannelAdapterStrategy` 仅保留纯粹出站发送契约（`channelType` / `sendTextReply` / `sendFileReply` / `prefersPublicFileUrl`），渠道启停与 `appId` 唯一归口 `WebAgentProperties.Channel`；
  - `ChannelIngressServiceImpl` 委托 `ChannelReplyTemplates`、`ChannelTaskCoordinator`（进度视图增强与仅面向绑定站点预览的 `TASK` 发布）与 `strategy/channel/delivery/ChannelDeliveryExecutor`（`ChatDeliveryStrategy` / `TaskDeliveryStrategy` / `PptDeliveryStrategy`），单轮支持同时交付 WebApp 预览与 `WORKSPACE_FILE` 文件（飞书直传字节 / QQ 公网签名直链），并支持飞书/QQ 入站文件与图片自动下载入库 MinIO 供 Task 沙箱读取（未绑定群友发文件直接拦截）；
  - `ChatModeHandler` 内聚处理 Web / IM 私聊 / IM 群聊场景的 `HarnessRunSpec` 组装（声明 `profileKey`：`web` / `im-dm` / `im-group`、提示词、群聊长期记忆隔离及 IM 专属 L2 工具挂载），与 `PptModeHandler`、`TaskModeHandler` 保持对称高内聚；`HarnessAgentExecutor.AgentCacheKey(mode, profileKey)` 直接消费规格自声明的 `profileKey`，执行器底层零渠道与布尔开关耦合；全项目 JSON 序列化/反序列化统一收敛至全局静态 `JsonUtils`（与 `Jackson2Config` 共用同一配置实例，零重复 `@Qualifier("jackson2ObjectMapper")` 注入）；
  - QQ 被动回复携带的 `msg_id` 超 5 分钟返回非 2xx 时，`QqBotHttpClient` 自动剥离 `msg_id`/`msg_seq` 降级为主动消息重试 1 次。
- **常驻 `CHAT` 主干 + `channel_task` / `channel_task_event` 分支→主干实时状态回流（L1 热推 + L2 按需深查）**：
  - 每个 IM 聊天窗口（DM / Group）通过 `channel_conversation_binding.trunk_conversation_id` 永久绑定 1 条常驻 `CHAT` 主干会话（仅 `/new` 时清空并归档任务）；
  - 严格守住「**1 独立作品 = 1 任务卡 `#seq` = 1 独立分支 `chat_conversation`**」铁律（`channel_task`）：发起新 PPT / Web 应用自动创建全新分支会话并分配 `#1`、`#2`…；
  - **L1 控制面事件热推（零污染主干 `AgentState`）**：新增轻量只追加事件表 `channel_task_event` 并由 `ChannelTaskManager` 组合多 DAO（`ChannelTaskMapper` + `ChannelTaskEventMapper`）统一聚合，在分支发起（`STARTED`）、续改（`CONTINUED`）、大纲就绪（`OUTLINE_READY`）、预览就绪（`PREVIEW_READY`）、PPT 就绪（`PPT_READY`，附页数与配图 `ready/total` 统计）、发布（`PUBLISHED`）、停止（`STOPPED`）、失败（`FAILED`）全节点记录简明事件；渲染 `/tasks` 与主干上下文前，`enrichTasksWithLiveProgress` 为 `RUNNING` 的 PPT 任务拼装「实时阶段/配图进度 `｜` 最新用户指令」（不覆盖指令正文）；每次 IM 路由（Slow Path Router）与主干 `CHAT` 轮次均自动实时注入 `<recent_channel_tasks>` 与 `<recent_channel_activity>`；
  - **L2 按需只读深查工具（`inspect_channel_task(taskSeq)`）**：`ChannelTaskInspectTool` 仅挂载于 IM 主干 `chat` Agent，且通过 AgentScope `RuntimeContext` 强绑定当前 `ChannelTaskWindowParam`（物理杜绝跨用户/跨群越权）；当用户追问具体某页配图缺失、兜底页列表、网站版本号或最近修改细节时，主干可 1 次调用即拿到实时结构化快照，彻底消除主干盲目调用 `memory_search` / `session_search` 却查不到最新分支动态的问题；
  - **关键阶段进度与 `/stop` 任务打断**：支持 `/stop [#编号]`、`#编号 关掉/停止` 与自然语言 `STOP_TASK` 立即调用 `TurnService.stopActiveTurnByConversation` 中断底层执行、收敛任务卡为 `STOPPED` 并落盘 `STOPPED` 事件。
- **统一 `ChannelRouter` 与「Model Proposes, Code Decides」安全门禁**：
  - **120s `CLARIFY` 续接**：多任务指代歧义时反问候选清单并暂存至 `ExpiringCache`（120s，附带 `clarifyAction: CONTINUE_TASK | PUBLISH_WEB_APP | STOP_TASK`），用户回复 `#1` / `1` / 标题关键词自动取出原请求执行；
  - **0ms Fast Path**：保留 8 个扁平一级斜杠指令（`/bind`、`/help`、`/new`、`/tasks`、`/ppt`、`/task`、`/publish [#编号]`、`/stop [#编号]`，已移除 `/web`）、显式前缀 `#编号`（仅对处于 `PREVIEW/PUBLISHED` 态的站点类 `TASK` 触发 `#2 发布`，纯脚本/文件类任务不误触发；`#1 关掉` 直通停止）、唯一 15 分钟内 `OUTLINE_DRAFT` 精确确认词；未绑定/停用群友 `allowLlmRouter=false`，0ms 硬拦截直通主干 `CHAT`；
  - **~300ms Slow Path**：仅对已绑定用户的模糊自然语言触发，系统提示词收敛于 `AgentPromptConstant.CHANNEL_ROUTER_SYSTEM_PROMPT`，动态注入 `<available_skills>` 与 `<attached_files>`，显式关闭 `enable_thinking` 与 `enable_search`、`temperature=0.0`，所有 `targetTaskSeq`、站点可发布状态、低置信度与超时均由 Java 核心硬校验。
- **全渠道统一反向 `/bind` 8 位绑定码 & 双键记忆隔离**：
  - 用户在 Web 个人中心「账号安全」Tab 调用 `POST /api/channels/bind-code` 获取一次性 8 位去易混字符绑定码（32^8 ≈ 1.1 万亿空间 + Redis TTL 300s），在飞书或 QQ 私聊/群聊发送 `/bind <code>` 通过 Lua `GET + DEL` 原子绑定或无缝换绑（换绑/解绑自动物理清理旧 DM 指针）；
  - **私聊（DM）**：必须先 `/bind`，会话同步至 Web 左侧栏（带飞书/QQ 徽标与 15 秒切屏节流同步），启用个人 `MEMORY.md`；支持 `chat`、`/ppt`、`/task`、`/publish [#seq]`、`/stop [#seq]`、`/tasks`、文件/图片直接发送及自然语言直达；
  - **群聊（Group）**：归属独立配置的**系统群聊服务账号**（`webagent.channel.group-bot-user-id`），`agent_user_key = "group:{channel}:{groupId}"` 且彻底关闭长期记忆/记忆工具/工作区上下文/Transcript；普通 `chat` 免绑定开放并注入 3 级降级 `speakerLabel`；已绑定群成员可在群内协同创作 PPT 与 Task 任务（网页/脚本/数据分析），支持 `/publish [#seq]` 一键发布与 `/stop [#seq]` 打断任务（群聊交付绝不下发会 403 的 `/c/{convId}`）；群小时频控统一收纳至单个 Redis Hash `channel:group:limit:{yyyyMMddHH}:{channel}:{groupId}`（field 为 `chat` / `ppt` / `task`，2h TTL）。
- **Redis Key 全景（`RedisKeyConstant` 共 9 个前缀，其中 IM 仅 2 个）**：
  - 通用与认证（7 个）：`turn:events:{turnId}`、`sandbox:slots`（全局沙箱引擎并发配额 Hash）、`auth:email:code:*`、`auth:email:cooldown:*`、`auth:email:daily:email:*`、`auth:email:daily:ip:*`、`oauth:state:{state}`；
  - IM 渠道（2 个）：`channel:bind:code:{code}`（Web→IM 一次性绑定码）、`channel:group:limit:{yyyyMMddHH}:{channel}:{groupId}`（群小时 Hash 频控）。
- **无状态 HMAC 文件签名下载**：`GET /api/artifacts/{id}/public-download/{filename}?exp=&sig=`（兼容路径段防 QQ 富媒体截断 query）使用域分离派生密钥常量时间验签，严格仅放行 `status == READY && kind IN (ppt_file, workspace_file)` 产物且强制 `Content-Disposition: attachment` + `X-Content-Type-Options: nosniff`。
- **关键配置段（`webagent.channel.*`）**：`public-base-url`、`bind-code-ttl-seconds`、`download-sign-ttl-seconds`、`download-sign-secret`、`group-bot-user-id`、`allow-unbound-group-chat`、`group-hourly-chat-limit`、`group-hourly-ppt-limit`、`group-hourly-task-limit`、`router.{enabled,model-slot,timeout-seconds}`、`feishu.*`、`qq-bot.*`。
- **生产上线前手工清单**：
  1. 在 PostgreSQL 手工执行 `docs/schema.sql` 增量 SQL（`chat_conversation` 3 列 + `channel_user_identity` + `channel_conversation_binding`（含 `trunk_conversation_id`）+ `channel_task` + `channel_task_event`）；
  2. 预置专用系统群聊服务账号，将其 `users.id` 写入 `WEBAGENT_CHANNEL_GROUP_BOT_USER_ID`；
  3. 飞书开发者后台启用「使用长连接接收事件」，订阅 `im.message.receive_v1` 并开通所需消息/资源权限；
  4. QQ 开放平台获取 `AppID` / `AppSecret` 并配置公网出口 IP 白名单；
  5. 当前双出站长连接依赖单实例部署（与 `docker-compose.prod.yml` 一致），未来多副本扩容前需补充选主单活锁。

---

## 6. 数据模型与 REST API 全览

### 6.1 数据库表清单（共 18 张业务/认证/渠道表 + AgentScope JDBC 官方表，详见 [schema.sql](schema.sql)）

| 分组 | 表名 | 职责 |
| :--- | :--- | :--- |
| **认证 / RBAC / OAuth** | `users` | 核心用户主表（`email` / `email_verified` / `phone` / `phone_verified` / `password_hash` / `nickname` / `avatar_url` / `status` / `last_login_at`） |
| | `roles` | 角色字典表（默认内置 `USER` / `ADMIN`） |
| | `permissions` | 细粒度权限字典表（Phase 2 预留） |
| | `user_roles` | 用户-角色多对多关联表 |
| | `role_permissions` | 角色-权限多对多关联表 |
| | `user_oauth_identities` | 第三方 OAuth 身份绑定表（含 `provider_family` / `provider` / `provider_app_id` / `provider_user_id` / `union_id` / `raw_profile` / 逻辑删除部分唯一索引） |
| **对话与轮次** | `chat_conversation` | 会话元数据（`mode`、`agent_id`、`parent_conversation_id`、`source_channel`、`source_scope`、`agent_user_key`） |
| | `chat_turn` | 轮次闸门与冷热分离遥测账本（6 聚合标量列 + `rewound` 回滚隔离 + 强类型 `telemetry jsonb` + `before_context_size`/`after_context_size` 切片水位，`uk_turn_active` 防并发，`idx_turn_user_time` 支撑按日聚合） |
| | `chat_message` | 展示消息与结构化 `blocks jsonb`（含文本、思考、工具、产物卡、可选群聊 `sender` 块） |
| | `tool_call_log` | 工具调用审计日志（含调用方 `source`、真实 `cost_ms` 与 `execute` `exit_code`） |
| **IM 渠道** | `channel_user_identity` | IM 外部身份 ↔ `users.id` 1:N 映射表（支持飞书 `unified` / QQ `dm` 与 `group_member` / 预留 Telegram，含逻辑删除部分唯一索引） |
| | `channel_conversation_binding` | IM 聊天窗口（DM/Group）↔ 常驻主干 `trunk_conversation_id` 指针表（DB 保留可空旧列 `active_conversation_id` 零停机兼容） |
| | `channel_task` | IM 窗口轻量任务账本表（1 作品 = 1 任务卡 `#seq` = 1 独立分支 `conversation_id`，含状态、摘要、公开链接、主干增量水位 `last_trunk_msg_id` 与归档标志） |
| | `channel_task_event` | IM 分支任务控制面只追加活动事件表（记录 `STARTED` / `CONTINUED` / `OUTLINE_READY` / `PREVIEW_READY` / `PPT_READY` / `PUBLISHED` / `STOPPED` / `FAILED`，支撑 Router 与主干 `<recent_channel_activity>` L1 热推与 L2 详情查询） |
| **站点与产物** | `site` | 多应用站点实体（Task 会话触发 `init_web_app` 时懒建，`current_version` / `preview_version`） |
| | `artifact` | 统一 MinIO 对象索引（`web_app` / `workspace_file` / `upload` / `ppt` / `ppt_file` / `site_dist` / `site_src` 等） |
| | `deploy_version` | 站点预览、发布与回滚历史（关联 `dist` 与 `src` artifact） |
| **PPT 文稿** | `ppt_deck` | PPT 演示文稿主表（主题、大纲 JSON、分页 JSON、导出的 `.pptx` artifact 关联） |
| **AgentScope 官方** | `agentscope_store` / `agentscope_*_state` / `agentscope_skills` / `agentscope_skill_resources` | 工作区记忆（`MEMORY.md`）、对话状态及平台级 Skill 技能仓库持久化（由 `agentscope-extensions-jdbc` 与 `agentscope-extensions-skill-postgresql-repository` 管理） |

### 6.2 REST API 全览（统一 GET / POST + `Result<T>`）

| 控制器 | 路由前缀 | 核心接口 |
| :--- | :--- | :--- |
| `UserController` | `/api/users` | **公开**：`POST /email/code`、`POST /register`、`POST /login`、`POST /login/email-code`、`POST /password/reset`、`POST /logout`、`GET /oauth/{provider}/authorize`、`POST /oauth/{provider}/callback`<br>**需登录**：`GET /profile`、`POST /profile/update`、`POST /password/update`、`POST /email/bind-code`、`POST /email/bind`、`POST /oauth/{provider}/bind-url`、`POST /oauth/{provider}/unbind`、`GET /memory`、`POST /memory/update`、`POST /memory/daily/delete`、`GET /usage/daily`（`days=1..90`，PostgreSQL 端按日聚合）、`POST /model-preference`（持久化默认模型偏好）<br>**角色守卫（`AdminRoleInterceptor`）**：`GET ""`（通用用户管理分页搜索与配额概览）、`POST /status`（账号启停，防自禁/防禁最后管理员，实时阻断既有 JWT） |
| `QuotaController` | `/api/quotas` | **需登录**：`GET /me`（查询个人资源配额账户，默认 `LLM_TOKEN`）、`GET /me/ledger`（分页查询个人配额变动流水）<br>**角色守卫（`AdminRoleInterceptor`）**：`POST /tier`（调整用户配额等级 0/1/2，升级自动补齐基线、降级不倒扣）、`POST /grant`（手动赠送/扣减配额）、`GET /ledger`（查看目标用户配额流水）；全操作统一入参 `QuotaOperationDTO` |
| `ModelProviderController` | `/api/model-providers`、`/api/models` | **需登录**：`GET /api/model-providers`、`POST /api/model-providers/save`（支持 `OPENAI_COMPAT` / `ANTHROPIC`，强制公网 HTTPS + `PublicUrlGuardUtils` SSRF 校验 + `AesGcmCryptoUtils` AES-256-GCM 加密）、`POST /api/model-providers/delete`、`POST /api/model-providers/test`（实时连通性探测）、`GET /api/models/available`（平台默认 + 已启用自定义分组） |
| `ConversationController` | `/api/chat/conversations` | `POST ""`、`GET ""`、`GET /{id}`（含 `workspaceFiles` 与整会话聚合 `telemetry`）、`GET /{id}/messages`（含助手消息批量回填 `usage`）、`POST /{id}/fork`（`task` 模式拒分叉）、`POST /{id}/promote`、`POST /{id}/delete` |
| `TurnController` | `/api/chat/turns` | `POST ""`、`POST /edit-last`、`GET /{id}/events`（SSE）、`POST /{id}/stop` |
| `SiteController` | `/api/sites` | `GET ""`、`GET /{siteId}`、`GET /{siteId}/versions`、`GET /{siteId}/files`、`GET /{siteId}/file`、`GET /{siteId}/download`、`POST /{siteId}/publish`、`POST /{siteId}/rollback` |
| `PptController` | `/api/ppt` | `GET /themes`、`GET /by-conversation/{conversationId}`、`POST /{deckId}/outline/update`、`POST /{deckId}/slide/update`、`POST /{deckId}/theme` |
| `ChannelBindController` | `/api/channels` | **需登录**：`POST /bind-code`（生成 8 位反向 `/bind` 码）、`GET /bindings`（查询已绑定 IM 渠道）、`POST /bindings/{id}/unbind`（解绑渠道并清理 DM 指针） |
| `SkillController` | `/api/skills` | **需登录**：`GET /available`（面向全量用户返回已启用 Skill 轻量简介目录）<br>**当前由 `AdminRoleInterceptor` 按角色守卫（未来支持按用户/归属权细粒度鉴权）**：`GET ""`、`GET /{name}`、`POST /save`、`POST /{name}/toggle`、`POST /{name}/delete`、`POST /import-git`（1 步受控公开 HTTPS Git 拉取与安全扫描导入） |
| `ArtifactController` | `/api/artifacts` | **需登录**：`POST /upload`、`GET /{id}/content`（PPT JSON）、`GET /{id}/raw`（安全原始文件流，仅光栅图/PDF inline，其余强制 attachment + CSP sandbox）、`GET /{id}/download`<br>**免登 HMAC 验签**：`GET /{id}/public-download/{filename}`（放行 `READY && (ppt_file | workspace_file)`，强制 attachment + nosniff） |
| `FileController` | `/api/files` | `POST /upload`、`POST /upload/batch`、`GET /view/{*objectKey}`（公开只读代理 MinIO 对象） |
| `SiteAuthzController` | `/internal` | `GET /internal/site-authz`（仅 Nginx `internal` 子请求调用） |
| `DevStaticSiteController` | `/sites/**`、`/sites-preview/**` | 仅本地开发态开启 `webagent.site.dev-static-serving=true` 时生效 |

---

## 7. 依赖矩阵与项目目录结构

### 7.1 核心技术栈版本（与 `pom.xml` / `frontend/package.json` 严格一致）

| 层级 | 组件 | 当前版本 | 说明 |
| :--- | :--- | :--- | :--- |
| **后端运行时** | Java / Spring Boot | `Java 21` / `Spring Boot 4.1.1` | 启用 `server.forward-headers-strategy: native` |
| **ORM / 数据库** | MyBatis-Plus / PostgreSQL | `mybatis-plus-spring-boot4-starter 3.5.17` / PG `15+` | 含 `PgJsonbTypeHandler` 与 `AuditMetaObjectHandler` |
| **AI Harness** | AgentScope Java | `2.0.5`（`harness` + `dashscope` + `openai` + `anthropic` + `jdbc` + `oss` + `sandbox-agentrun` + `skill-postgresql-repository` + `skill-git-repository`） | 配置 `maven-central-direct` 直连仓库；通过 `ModelRoutingMiddleware(order=10)` 动态切模型 |
| **缓存与发信** | Spring Data Redis / Spring Boot Mail | Boot 4.1.1 管理 | Redis Stream SSE + Lua 原子脚本 + SMTP 465 SSL |
| **存储与文档** | Aliyun OSS / MinIO / Apache POI / PDFBox | `aliyun-sdk-oss 3.18.5` / `minio 9.0.4`（OkHttp `5.5.1`）/ `poi-ooxml 5.4.1` / `pdfbox 3.0.5` | `ObjectStorageManager` 统一隔离 `oss`/`minio` |
| **IM 渠道 SDK** | Feishu `oapi-sdk` / OkHttp | `oapi-sdk 2.8.2` / `okhttp 5.5.1` | 飞书内置 shaded OkHttp 与主工程零冲突；QQ Gateway 复用 `externalOkHttpClient` |
| **认证** | JJWT | `0.13.0` | 纯无状态 HS256 JWT + `HttpOnly` Cookie |
| **前端** | Vue / Vite / Pinia / Router / Tailwind / Vitest / 预览引擎 | Vue `3.5.46` / Vite `8.3.8` / Pinia `4.1.0` / Router `4.6.5` / Tailwind `4.3.5` / Vitest `5.1.1` / `docx-preview` / `xlsx` / `pptx-preview` / `highlight.js` | 包管理器 `pnpm@9`；三件套与高亮全部懒加载独立拆包 |

> **Jackson 2 / 3 共存说明**：Spring Boot 4 WebMVC 使用 Jackson 3（`tools.jackson`），AgentScope 2.0.5 依赖 Jackson 2（`com.fasterxml.jackson`），后端通过 `Jackson2Config` 独立提供 `@Qualifier("jackson2ObjectMapper")` Bean，避免混用。

### 7.2 实际目录结构

```text
web-agent/
├── src/main/java/com/mcc/webagent/
│   ├── agent/          # AgentScope Harness：mode / sandbox / builder / tool / middleware / memory / event / telemetry / model / context
│   ├── channel/        # IM 入站长连接网关与统一路由：gateway（AbstractChannelWsGateway、FeishuWsGateway、QqWsGateway）/ router（ChannelRouter、ChannelRouteDecision）/ util（GroupSpeakerLabelUtils、PptOutlineFormatter、ChannelContextFormatter）
│   ├── common/         # constant / enums / exception / result / util（ExpiringCache、BeanCopyUtils、JwtUtils、ArtifactDownloadSignUtils、PasswordHashUtils、MailTemplateUtils、ToolOutputParser、TurnTelemetryAssembler 等）
│   ├── config/         # WebAgentProperties、WebMvcConfig、AuthTokenInterceptor、AuditMetaObjectHandler、ExternalHttpClientConfig、AgentScopeConfig、MinioConfig、Jackson2Config、SiteLinkConfig、PgJsonbTypeHandler、AsyncConfig
│   ├── controller/     # 10 个纯薄 REST 控制器（含 ChannelBindController）
│   ├── manager/        # UserAccountManager、ArtifactManager、ChannelBindingManager、ChannelTaskManager、TurnPersistenceManager、PptDeckManager、SkillRepositoryManager、AgentStateManager、AliyunOssObjectStorageManager、MinioObjectStorageManager
│   ├── mapper/         # MyBatis-Plus Mapper 接口
│   ├── model/          # request / param / dto / po / vo
│   ├── processor/      # 通用 Pipeline 责任链框架 + processor/ppt/*
│   ├── rpc/http/       # 外部 HTTP 防腐层（GitHubOAuthHttpClient、QqOAuthHttpClient、FeishuBotHttpClient、QqBotHttpClient、ResendMailHttpClient、ExternalAvatarHttpClient）
│   ├── service/        # 业务 Service 接口与 impl 实现（含 UserUsageServiceImpl、ChannelBindServiceImpl、ChannelIngressServiceImpl、ChannelTaskDeliveryHelper）
│   └── strategy/       # channel / mail / oauth / sandbox / site / ppt(block, image) 策略与 Executor
├── frontend/
│   ├── public/         # favicon.svg、epsilon-logo.png（128×128 邮件与品牌图标）
│   ├── src/
│   │   ├── api/        # client、auth、user、channel、conversation、site、ppt、artifact、skill
│   │   ├── components/ # BrandLogo、ProfileDialog、UserUsagePanel、Sidebar、ChatStream、TurnUsagePopover、Composer、SessionStatsDock、ArtifactCanvas、WebAppCanvas、FileArtifactCanvas、CodeViewer、PptCanvas、preview(DocxPreview/ExcelPreview/PptxPreview) 等
│   │   ├── composables/# useCanvasShell、useEmailCountdown
│   │   ├── router/     # /login、/register、/forgot-password、/oauth/:provider/callback、/、/c/:conversationId
│   │   ├── stores/     # auth、conversation、turn、site、fileArtifact、ppt、selection
│   │   ├── types/      # auth、channel、conversation、message、site、ppt、skill、sse
│   │   ├── utils/      # auth、blocks、clipboard、codeHighlight、filePreview、previewInspector、telemetry 等
│   │   └── views/      # LoginView、RegisterView、ForgotPasswordView、OAuthCallbackView、WorkspaceView
│   ├── nginx.conf / nginx-app-locations.inc / nginx-ssl.conf.template / docker-entrypoint-ssl.sh
│   └── tests/          # Vitest 单元测试套件
├── builder-image/      # Vue 3 + Vite + Tailwind + 离线 pnpm Store 沙箱镜像
├── deploy/             # .env.example、remote-deploy.sh
├── docs/               # 架构、认证专题、Schema、迁移 SQL、部署与历史计划归档
└── docker-compose.prod.yml / Dockerfile / .cnb.yml
```

---

## 8. 安全边界与后续演进规划

| 领域 | 当前现状 | 后续演进建议 |
| :--- | :--- | :--- |
| **同域 `<iframe>` 隔离** | 同域部署下所有 `/sites/` 与 `/sites-preview/` 均挂载严格 CSP（`connect-src 'none'; form-action 'none'; object-src 'none'; base-uri 'self'; frame-ancestors 'self'`） | 对外全面开放前，将 `webagent.site.preview-base-url` / `publish-base-url` 切至独立预览子域 + 隔离 Cookie |
| **RBAC 权限控制** | 已落地 `AdminRoleInterceptor` 实时查库校验 `/api/admin/**`、`/api/skills/**`（排除 `/api/skills/available`）、`/api/users`、`/api/users/status` 与 `/api/quotas/{tier,grant,ledger}` 的 `ADMIN` 角色；`AuthTokenInterceptor` 同步实时校验账号活跃态，确保禁用账号后既有 JWT 立即失效 | 后续按需基于 `permissions` / `role_permissions` 与资源归属权开放普通用户上传私有 Skill |
| **更多登录方式** | 已上线 邮箱密码 / 邮箱验证码 / GitHub / QQ 互联；手机号登录暂缓（受国内个人开发者短信签名政策限制） | 后续按需评估阿里云「号码认证服务（短信认证）」+ 人机校验，或办理个体户后一次性解锁微信扫码 + 企业短信 |
| **云端构建沙箱** | 已落地 `strategy/sandbox/` 双引擎策略：支持本地 Docker（默认 1C/1GB）与阿里云 AgentRun（FC 3.0 MicroVM）按 `WEBAGENT_SANDBOX_PROVIDER` 一键切换；接入阿里云 OSS 统一承接业务存储、预签名 `uploads/` 直拉与官方 `OssSnapshotSpec` 快照，支持 100+ 并发连接池 | 后续按需以单类零侵入扩展 E2B / OpenSandbox 策略，并可为 AgentRun 模板配 ACR 自定义镜像预热依赖 |
| **自动化验证** | 后端 `mvn test` 322 用例 + 前端 Vitest 134 用例及 `vite build` 全部自动化通过 | 同步更新 `e2e-tests/` Playwright 端到端用例适配 Task 模式、Office 预览与 Skill 管理流程 |

---

## 9. 官方文档速查索引

| 分类 | 官方文档 |
| :--- | :--- |
| **AgentScope Java 2.x** | [快速开始](https://java.agentscope.io/v2/zh/docs/quickstart) · [Harness 架构](https://java.agentscope.io/v2/zh/docs/harness/architecture) · [Memory 记忆系统](https://java.agentscope.io/v2/zh/docs/harness/memory) · [Sandbox 沙箱](https://java.agentscope.io/v2/zh/docs/harness/sandbox) · [分布式存储集成](https://java.agentscope.io/v2/zh/integration/distributed) |
| **Spring / ORM / 存储** | [MyBatis-Plus Boot 4 Starter](https://baomidou.com/getting-started/install/) · [Spring MVC 异步 SSE](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-ann-async.html#mvc-ann-async-http-streaming) · [MinIO Java SDK](https://min.io/docs/minio/linux/developers/java/API.html) · [Redis Streams](https://redis.io/docs/latest/develop/data-types/streams/) |
| **OAuth & 邮件** | [GitHub OAuth Apps 文档](https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/authorizing-oauth-apps) · [QQ 互联 OAuth 2.0 开发文档](https://wiki.connect.qq.com/%E4%BD%BF%E7%94%A8authorization_code%E8%8E%B7%E5%8F%96access_token) · [阿里云邮件推送 SMTP 文档](https://help.aliyun.com/zh/direct-mail/) |
| **网关与构建** | [Nginx `auth_request`](https://nginx.org/en/docs/http/ngx_http_auth_request_module.html) · [Vite 相对路径构建](https://vite.dev/guide/build.html#relative-base) · [Vue Router Hash 模式](https://router.vuejs.org/guide/essentials/history-mode.html#Hash-Mode) |
