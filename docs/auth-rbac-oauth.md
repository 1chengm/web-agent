# 认证、RBAC、邮件验证码与第三方 OAuth 2.0 架构与接入指南

> **对应代码版本**：`v0.4.2`（2026-12-05）  
> **适用范围**：账号注册/登录、邮箱验证码、品牌化邮件模板、GitHub & QQ 互联 OAuth 2.0、个人中心安全管理与后续新渠道扩展。

---

## 1. 数据模型与 RBAC 表结构（6 表体系）

完整建表 DDL 与种子数据见 [docs/schema.sql](schema.sql)。

```mermaid
erDiagram
    users ||--o{ user_roles : "拥有角色"
    roles ||--o{ user_roles : "分配给用户"
    roles ||--o{ role_permissions : "关联权限"
    permissions ||--o{ role_permissions : "授予角色"
    users ||--o{ user_oauth_identities : "绑定第三方身份"

    users {
        bigint id PK
        varchar email "可空, 小写标准化, 逻辑未删唯一"
        boolean email_verified
        varchar phone "预留, 可空"
        boolean phone_verified
        varchar password_hash "PBKDF2-HMAC-SHA256, OAuth 静默注册可空"
        varchar nickname
        varchar avatar_url
        smallint status "1=NORMAL, 0=DISABLED"
        timestamptz last_login_at
        smallint delete_flag
    }

    user_oauth_identities {
        bigint id PK
        bigint user_id FK
        varchar provider_family "GITHUB / QQ / WECHAT / GITEE / FEISHU"
        varchar provider "GITHUB / QQ"
        varchar provider_app_id "AppID / ClientID"
        varchar provider_user_id "GitHub ID / QQ OpenID"
        varchar union_id "跨应用归属标识（可选）"
        varchar provider_username
        varchar provider_nickname
        varchar provider_avatar
        varchar provider_email
        jsonb raw_profile
        timestamptz last_login_at
        smallint delete_flag
    }
```

### 核心约束
1. **逻辑删除兼容部分唯一索引**：`users.email`、`users.phone` 与 `user_oauth_identities(provider, provider_app_id, provider_user_id)` / `(user_id, provider, provider_app_id)` 均通过 `WHERE delete_flag = 0` 建立部分唯一索引，支持账号解绑后重新绑定。
2. **默认角色种子**：新用户注册（邮箱注册或 OAuth 静默注册）由 `UserAccountManager.insertUser(UserCreateDTO)` 自动分配内置 `USER` 角色；`ADMIN` 角色同步内置于 `roles` 表，Phase 2 可基于 `permissions` / `role_permissions` 无痛接入细粒度鉴权。
3. **审计时间自动填充**：`UserPO` 与 `UserOAuthIdentityPO` 使用 `@TableField(fill = FieldFill.INSERT / INSERT_UPDATE)` 配合 `AuditMetaObjectHandler` 自动维护 `createdAt` / `updatedAt`，严禁透传 `OffsetDateTime now` 参数。

---

## 2. 认证与账号安全闭环

### 2.1 无状态 JWT 与鉴权链路
- **签发与读取**：`JwtUtils`（JJWT `0.13.0`）签发 HS256 JWT（默认 TTL 7 天），登录/注册成功时响应体返回 `{token, user}` 并同步下发 `HttpOnly; SameSite=Lax; Path=/` Cookie（`access_token`）。
- **双通道拦截**：`AuthTokenInterceptor` 优先读取 `Authorization: Bearer <JWT>`，缺失时降级读取 `access_token` Cookie，解析出 `userId` 写入线程上下文 `UserContextUtils`；`WebMvcConfig` 显式放行：
  - `/api/users/email/code`、`/register`、`/login`、`/login/email-code`、`/password/reset`、`/logout`
  - `/api/users/oauth/*/authorize`、`/api/users/oauth/*/callback`
  - `/api/files/view/**`
- **静态站鉴权**：`GET /internal/site-authz`（仅 Nginx `internal` 子请求可达）从 Cookie 无状态验签校验 `currentUserId == pathUserId`，返回 `204` 或 `401`。

### 2.2 密码与邮箱账号规则
| 场景 | 接口 | 核心校验规则 |
| :--- | :--- | :--- |
| 邮箱注册 | `POST /api/users/register` | 校验 `REGISTER` 验证码 → 校验密码（6–128 位）→ PBKDF2-HMAC-SHA256 哈希 → 创建用户并分配 `USER` 角色 → 签发 JWT + Cookie |
| 密码登录 | `POST /api/users/login` | 按标准化小写邮箱查询 → 校验账号状态与密码哈希 → 更新 `last_login_at` |
| 邮箱验证码登录 | `POST /api/users/login/email-code` | 校验 `LOGIN` 验证码 → **未注册邮箱严格返回 404（`USER_NOT_FOUND`，"该邮箱尚未注册"）**，不自动创建新账号 |
| 忘记密码重置 | `POST /api/users/password/reset` | 校验 `RESET_PASSWORD` 验证码 → 重写 `password_hash`（不直接签发登录态，引导用户使用新密码登录） |
| 绑定 / 换绑邮箱 | `POST /api/users/email/bind-code` + `POST /api/users/email/bind` | 仅已登录态可用；校验目标邮箱未被其他活跃账号占用 → 校验 `BIND_EMAIL` 验证码 → 更新 `email` 与 `email_verified=true` |
| 设置 / 修改密码 | `POST /api/users/password/update` | 无密码用户（如纯 OAuth 静默注册）可直接设置初始密码；已有密码用户必须先校验 `oldPassword` |

---

## 3. 邮箱验证码风控与品牌化邮件模板

### 3.1 Redis 哈希 + Lua 原子脚本风控（`EmailVerificationServiceImpl`）
- **四场景物理隔离**：`REGISTER` / `LOGIN` / `RESET_PASSWORD` / `BIND_EMAIL` 分别使用独立 Redis Key `auth:email:code:{purpose}:{email}` 与冷却 Key `auth:email:cooldown:{purpose}:{email}`，且 `codeHash = SHA256(purpose + ":" + email + ":" + code)`，彻底杜绝跨场景重放。
- **限流与防刷**：
  - 冷却锁：`SET NX EX 60`（默认 60 秒）；
  - 邮箱日限额：默认 20 次/天（`auth:email:daily:email:{yyyyMMdd}:{email}`）；
  - 客户端 IP 日限额：默认 60 次/天（依赖 `server.forward-headers-strategy: native` + `ClientIpUtils` 提取真实 IP）；
  - 失败自动回滚：发信抛出异常时立即删除刚写入的验证码键与冷却键，避免用户被无故锁死 60 秒。
- **一次性原子消费**：校验通过 Lua 脚本原子完成「比对哈希 → 命中即 `DEL` 返回 `1` / 未命中 `HINCRBY attempts 1`，达上限（默认 5 次）立即 `DEL` 返回 `-2`」。

### 3.2 发信策略与品牌化 HTML 模板
- **策略矩阵（`strategy/mail/`）**：
  - `console`（默认本地开发）：打印结构化日志（含验证码，不外发真实邮件）；
  - `smtp`（生产推荐）：`SmtpMailSenderStrategy` 基于 `JavaMailSenderImpl` 支持 465 SSL 与 STARTTLS，生产直连阿里云邮件推送 `smtpdm.aliyun.com:465`；
  - `resend`：`ResendMailSenderStrategy` 委托 `rpc/http/ResendMailHttpClient` 调用 Resend HTTP API。
- **品牌化邮件模板（`MailTemplateUtils` + `VerificationMailParam`）**：
  - 全内联样式 + `<table>` 布局，兼容 QQ 邮箱、网易邮箱、Gmail、Apple Mail、Outlook；
  - 顶部 Epsilon 四色条（`#183153 / #0D6E76 / #EAB028 / #B53E24`）+ 128×128 PNG 图标（`frontend/public/epsilon-logo.png`，默认加载 `{siteUrl}/epsilon-logo.png`，避开邮件客户端屏蔽 SVG 及 CID 伪附件回形针问题）；
  - 场景胶囊 + 高对比等宽验证码卡片 + 安全提醒 + 底部官网链接（`WEBAGENT_MAIL_SITE_URL`，默认 `https://www.epsilon.beauty`）与「进入工作台 →」入口，纯文本正文同步包含官网地址。

---

## 4. 第三方 OAuth 2.0 架构与渠道明细

### 4.1 统一业务编排（`OAuthServiceImpl`）
1. **发起授权**：`GET /api/users/oauth/{provider}/authorize`（登录态外）或 `POST /api/users/oauth/{provider}/bind-url`（已登录态），生成 32 字节安全随机 `state` 存入 Redis（TTL 600s，`OAuthStateDTO` 记录 `action` / `provider` / `userId` / `redirect`）。
2. **回调消费**：前端统一回调路由 `/oauth/:provider/callback`（`OAuthCallbackView.vue`）将 `code` + `state` POST 至 `/api/users/oauth/{provider}/callback`，后端通过 Lua 脚本 `GET + DEL` 一次性消费 `state` 并校验 `provider` 一致性。
3. **`LOGIN` 决策树**：
   - 命中 `(provider, providerAppId, providerUserId)` → 校验账号状态、更新身份资料（含按需回填 `union_id`）与 `last_login_at` → 签发 JWT + Cookie；
   - 未命中，但渠道返回 **已验证邮箱**（`emailVerified == true`）且本地存在 **已验证同邮箱** 的正常账号 → 自动关联绑定并登录（若本地邮箱未验证则拒绝自动合并，防止账号劫持）；
   - 其他情况 → 静默注册新用户（分配 `USER` 角色，密码为空），并经 `ExternalAvatarHttpClient` 将外链头像 SSRF 安全下载并转存至 MinIO（失败平滑回退外链）。
4. **`BIND` 与 `UNBIND`**：
   - `BIND`：严格校验当前请求携带的登录会话 `currentUserId == state.userId`，仅写入/刷新绑定记录，**不下发新 Cookie**；
   - `UNBIND`：逻辑删除绑定记录前执行**防锁死校验**——若用户既无已验证邮箱/手机号，又无其他活跃 OAuth 绑定，则拒绝解绑（返回 `OAUTH_UNBIND_LOCKOUT`）。

### 4.2 已接入渠道对比

| 渠道 | `provider` 枚举 | 防腐层 (`rpc/http/`) | 策略 (`strategy/oauth/`) | 邮箱返回 | 头像与特殊处理 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **GitHub** | `GITHUB`（路径 `github`） | `GitHubOAuthHttpClient` | `GitHubOAuthProviderStrategy` | 拉取 `/user/emails`，仅采信 `primary && verified` 主邮箱 | `avatar_url` HTTPS 直拉转存 MinIO |
| **QQ 互联** | `QQ`（路径 `qq`） | `QqOAuthHttpClient` | `QqOAuthProviderStrategy` | 不返回邮箱（默认走静默注册或已登录绑定） | 1) `token` 与 `/oauth2.0/me` 兼容 `fmt=json`、JSONP `callback(...)` 与表单编码；<br>2) `unionIdEnabled` 默认 `false`（规避未申请 UnionID 权限时触发 `100048: companyid not set`）；<br>3) 优先选 `figureurl_qq_2` → `figureurl_qq` → `figureurl_qq_1`，并将 `http://` 自动升级 `https://` 后走 MinIO 转存 |

### 4.3 扩展新 OAuth 渠道的标准 4 步规范
1. **枚举与配置**：在 `OAuthProviderEnum` 新增枚举项（复用或扩展 `OAuthProviderFamilyEnum`），在 `WebAgentProperties.OAuth`、`application.yaml` 与 `deploy/.env.example` 增加配置段；
2. **防腐层（`rpc/http/`）**：新建 `*OAuthHttpClient`（`@Component` + `@RequiredArgsConstructor`，复用 `@Qualifier("externalHttpClient")` 与 `@Qualifier("jackson2ObjectMapper")`），多参封装 `*Param`；
3. **渠道策略（`strategy/oauth/`）**：新建 `*OAuthProviderStrategy implements OAuthProviderStrategy`，Spring 自动注册进 `OAuthProviderExecutor`，**核心 `OAuthServiceImpl` 零改动**；
4. **前端接入**：新增图标组件，在 `LoginView.vue`、`ProfileDialog.vue`、`OAuthCallbackView.vue`、`WorkspaceView.vue` 补齐按钮与展示文案，并补充前后端单元测试。

---

## 5. 生产 `.env` 关键配置参考

```env
# ---- 阿里云邮件推送（DirectMail SMTP 465 SSL）----
WEBAGENT_MAIL_PROVIDER=smtp
WEBAGENT_MAIL_FROM_ADDRESS=no-reply@mail.epsilon.beauty
WEBAGENT_MAIL_FROM_NAME=Epsilon
WEBAGENT_MAIL_SITE_URL=https://www.epsilon.beauty
WEBAGENT_MAIL_LOGO_URL=
WEBAGENT_MAIL_SMTP_HOST=smtpdm.aliyun.com
WEBAGENT_MAIL_SMTP_PORT=465
WEBAGENT_MAIL_SMTP_USERNAME=no-reply@mail.epsilon.beauty
WEBAGENT_MAIL_SMTP_PASSWORD=你的SMTP密码
WEBAGENT_MAIL_SMTP_SSL_ENABLED=true
WEBAGENT_MAIL_SMTP_STARTTLS_ENABLED=false

# ---- GitHub OAuth 2.0 ----
WEBAGENT_OAUTH_GITHUB_ENABLED=true
WEBAGENT_OAUTH_GITHUB_CLIENT_ID=你的GitHubClientID
WEBAGENT_OAUTH_GITHUB_CLIENT_SECRET=你的GitHubClientSecret
WEBAGENT_OAUTH_GITHUB_REDIRECT_URI=https://www.epsilon.beauty/oauth/github/callback

# ---- QQ 互联 OAuth 2.0 ----
WEBAGENT_OAUTH_QQ_ENABLED=true
WEBAGENT_OAUTH_QQ_CLIENT_ID=你的QQ互联AppID
WEBAGENT_OAUTH_QQ_CLIENT_SECRET=你的QQ互联AppKey
WEBAGENT_OAUTH_QQ_REDIRECT_URI=https://www.epsilon.beauty/oauth/qq/callback
WEBAGENT_OAUTH_QQ_UNION_ID_ENABLED=false
```

> **常见排错提示**：
> - 阿里云邮件推送若报错 `436 "MAIL FROM" doesn't conform with authentication`，请确保 `WEBAGENT_MAIL_FROM_ADDRESS` 与 `WEBAGENT_MAIL_SMTP_USERNAME` 完全一致（均为控制台已配置的发信地址，例如 `no-reply@mail.epsilon.beauty`）。
> - OAuth 接口报错 `20014`（"不支持或未启用的第三方登录渠道"）时，请核对对应渠道的 `ENABLED=true` 且 `CLIENT_ID` / `CLIENT_SECRET` / `REDIRECT_URI` 均非空。
