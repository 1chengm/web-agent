# 自定义模型供应商、通用配额管理、用户管理与统一设置中心实施方案（V2）

> **文档日期**：2026-12-23  
> **适用基线**：`web-agent`（`v0.9.0` · Java 21 · Spring Boot 4.1.1 · AgentScope Java `2.0.5` · PostgreSQL 15+ · Vue 3 / Pinia / Tailwind CSS v4）  
> **定位**：面向后续实施 Agent 直接执行的生产级全栈落地方案（覆盖 BYOK 多协议模型供应商、通用资源配额预冻结/结算账本、通用用户管理与配额分级、固定尺寸统一设置中心与 Skills 交互治理）  
> **前置基线**：`v0.9.0` 已落地 `RequestContextMiddleware(order = -100)`、`TurnTelemetryProjection`、`SessionStatsDock.vue`、`TurnUsagePopover.vue` 与 `UserUsagePanel.vue`

---

## 1. 冻结的产品决策与改造边界

### 1.1 已拍板的核心业务规则

| 主题 | 最终冻结规则 |
| :--- | :--- |
| **自定义模型供应商（BYOK）** | 第一版仅开放 **OpenAI 兼容（`OPENAI_COMPAT`）** 与 **Anthropic Messages（`ANTHROPIC`）** 两种协议，不单独开放 DashScope 特定供应商；支持「常用第三方预设 + 自定义模型 API」；全程强制公网 HTTPS + SSRF 校验（不留私网绕过开关）；用户使用自有模型时**免扣平台配额**。 |
| **模型切换交互与持久化** | 位置与 DeepSeek Harness 一致：**置于 `Composer.vue` 输入框底部右侧（发送按钮左侧）**；切换后同步更新用户默认偏好（`users.default_model_ref`），新会话自动沿用，且任意轮次均可随时切换。 |
| **通用配额管理域** | 面向全平台一切可计量资源（`resource_code`，首期为 `LLM_TOKEN`，后续 `IMAGE_GEN` / `SANDBOX_MINUTES` 等 0 改表复用同一套表与接口）；三核心标量：**总量（`total_amount`）- 已冻结（`frozen_amount`）- 已扣减（`used_amount`）= 可用额度**；全部配额操作收敛为单一纯 POJO **`QuotaOperationDTO`**。 |
| **配额等级枚举（`QuotaTierEnum`）** | 数字枚举：`0` = 无限额度（`UNLIMITED`，免冻结免扣减，**IM 群聊服务号 `group-bot-user-id` 直接设为 `0` 级走原群小时频控**）；`1` = 普通默认用户（`STANDARD`，默认 **5,000,000 / 5M**）；`2` = 会员等级（`PRO`，默认 **50,000,000 / 50M**），各等级默认值均支持 `application.yaml` 配置。 |
| **预冻结与扣减口径** | **固定基线预冻结 `F = 50,000`（50K）**（请求前不做重型历史上下文估算，0 额外反序列化开销；余额不足 50K 但 `>= 1,000` 时采用**残额兜底** `actualFrozen = min(50_000, available)`；终态按真实用量多退少补，并辅以内存级步级止损护栏）；缓存读享 **0.2x 折扣**：`billed = max(0, promptTokens - cachedTokens) + round(cachedTokens * 0.2) + completionTokens`；后台辅助调用（`compact` / `memory` / `router`）**免扣用户配额、不做限制**。 |
| **异常冻结回收边界** | 本期仅实现**执行 `finally` 结算/释放 + 进程启动孤儿轮次自愈**（复用 `TurnPersistenceManager.reconcileOrphanTurns`）；预留通用 `releaseStaleFreezes` 接口供后期对接 XXL-JOB 定时巡检，**本期不做定时调度**。 |
| **通用用户管理（去 `Admin` 前缀）** | 严格对齐 `SkillController` 全库去 `Admin` 前缀规约：领域类/DTO/VO/前端组件均不带 `Admin` 前缀（仅在 `WebMvcConfig` 中通过 `AdminRoleInterceptor` 对管理写/列表路径做 `ADMIN` 角色鉴权，前端按 `isAdmin` 显隐入口）。功能覆盖：分页搜索/按等级与状态筛选、调整配额等级（**升级自动补齐至新等级基线且不倒扣超额部分，降级仅改等级不倒扣**）、手动增减配额（写流水）、查看用户配额流水、启用/禁用账号（实时生效）。 |
| **统一设置中心 & Skills 治理** | 重构 `ProfileDialog.vue` 为**固定尺寸左右分栏设置弹窗**（桌面端 `896 × 672px` 零跳动，对齐 DeepSeek Harness & Antigravity）；将独立 `SkillManagerModal.vue` 内嵌为右侧面板并移除 `Sidebar.vue` 左下角零散技能按钮；移除 `Composer.vue` 中 `available-skills-pill` 的原生 `:title` 平铺刷屏，改为精致 Top Layer `popover="auto"` 列表。 |

### 1.2 明确不做（保持改动面克制）
- 不引入 XXL-JOB 或 `@Scheduled` 定时对账线程（仅保留 `releaseStaleFreezes` 领域方法位）；
- 不新增优惠券/兑换码/支付订单表（统一收口 `UserQuotaService.grant(QuotaOperationDTO)` + `biz_no` 幂等键，后续接券/支付 0 改表直调）；
- 不做 RBAC 角色授予/撤销页面（仅做账号启停 + 配额等级/调额）；
- 不留私网/内网自定义供应商 URL 放行开关（始终严格公网 HTTPS + SSRF 防护）；
- 不做模型货币定价估算（沿用纯 Token 配额口径）。

---

## 2. 总体架构与核心数据流

```mermaid
flowchart TD
    subgraph UI["Vue 3 前端（固定尺寸设置中心 + Composer 模型切换）"]
        Settings["ProfileDialog（固定 896×672 左右分栏）\n账号与配额 | 安全与绑定 | 模型供应商 | 长期记忆 | 用量统计 | 技能仓库* | 用户管理*"]
        Comp["Composer.vue\n左侧 Skills 精简 Popover + 右侧 DSH 风格模型选择器"]
    end

    subgraph API["REST 控制器层（全 GET/POST + Result，零 Admin 前缀）"]
        UserApi["UserController (/api/users/**：资料/偏好 + 角色守卫列表与启停)"]
        QuotaApi["QuotaController (/api/quotas/**：自查配额流水 + 角色守卫调级/增配/查流水)"]
        ProvApi["ModelProviderController (/api/model-providers/**, /api/models/available)"]
        TurnApi["TurnController (/api/chat/turns/**)"]
    end

    subgraph Domain["核心领域服务（Controller → Service → Manager → Mapper）"]
        QuotaSvc["UserQuotaService（统一入参 QuotaOperationDTO：init / freeze / settle / release / grant / changeTier）"]
        ProvSvc["UserModelProviderService（AES-256-GCM 加密 + PublicUrlGuardUtils SSRF 校验 + URL 归一化 + 探针测试）"]
        UserSvc["UserService（用户管理列表、状态启停，复用 UserAccountManager + UserQuotaService）"]
        TurnSvc["TurnServiceImpl（TransactionTemplate 极短事务冻结 + 步级止损 + 终态多退少补）"]
    end

    subgraph Agent["AgentScope 2.0.5 运行时（复用原单例缓存，零缓存爆炸）"]
        Factory["ModelFactory（平台槽位 + 有界 LRU 用户模型缓存：OpenAI / Anthropic）"]
        RouteMw["ModelRoutingMiddleware (order = 10)\n按 RuntimeContext 替换 input.model()"]
        OptMw["TurnOptionsMiddleware (order = 1)\n按协议隔离百炼私有参数"]
        ReqMw["RequestContextMiddleware (order = -100)\n零改造自动观测切后模型与窗口"]
        PptCli["PptLlmClient（支持透传当轮 ResolvedModel）"]
    end

    subgraph PG["PostgreSQL 15+"]
        TQuota[("user_quota (user_id, resource_code)")]
        TLedger[("user_quota_ledger (uk biz_no + uk freeze_biz_no)")]
        TProv[("user_model_provider (AES-GCM 密文)")]
        TUsers[("users (+default_model_ref)")]
    end

    Settings --> UserApi & QuotaApi & ProvApi
    Comp --> TurnApi & ProvApi & UserApi
    QuotaApi --> QuotaSvc
    ProvApi --> ProvSvc
    UserApi --> UserSvc --> QuotaSvc
    TurnApi --> TurnSvc
    TurnSvc -->|"PLATFORM 预冻结/终态结算"| QuotaSvc
    TurnSvc -->|"解析目标模型"| Factory
    ProvSvc --> TProv
    QuotaSvc --> TQuota & TLedger
    Factory --> RouteMw --> OptMw --> ReqMw
    Factory --> PptCli
```

---

## 3. 分模块实施方案（M1 ~ M6）

---

### 模块 M1：数据库迁移脚本（DDL + 存量回填 DML）

- **新增迁移脚本**：`docs/2026-12-23-provider-quota-migration.sql`（完全幂等，PostgreSQL 15+ 可重复执行）
- **同步基线文件**：`docs/schema.sql`

#### 3.1.1 核心 DDL 定义

```sql
begin;

-- 1. users 表新增用户默认模型偏好（null 或 'platform' 表示使用平台默认模型；'provider:{id}:{modelId}' 表示自定义模型）
alter table users
    add column if not exists default_model_ref varchar(128);

-- 2. 通用用户资源配额主表（不局限于 Token，按 (user_id, resource_code) 唯一）
--    可用额度 = total_amount - frozen_amount - used_amount
create table if not exists user_quota (
    id            bigserial    primary key,
    user_id       bigint       not null references users (id),
    resource_code varchar(32)  not null default 'LLM_TOKEN', -- 资源编码：LLM_TOKEN / 未来 IMAGE_GEN 等
    quota_tier    smallint     not null default 1,           -- 0=无限(UNLIMITED) 1=默认(STANDARD:5M) 2=会员(PRO:50M)
    total_amount  bigint       not null default 5000000,     -- 总配额
    frozen_amount bigint       not null default 0,           -- 当前运行中预冻结总量
    used_amount   bigint       not null default 0,           -- 已正式结算扣减总量
    version       int          not null default 0,           -- 乐观锁/变更版本
    created_at    timestamptz  not null default now(),
    updated_at    timestamptz  not null default now(),
    constraint chk_user_quota_non_negative
        check (total_amount >= 0 and frozen_amount >= 0 and used_amount >= 0)
);

create unique index if not exists uk_user_quota_resource
    on user_quota (user_id, resource_code);
create index if not exists idx_user_quota_tier
    on user_quota (resource_code, quota_tier);

-- 3. 通用配额不可变流水账本表（精简字段 + 双唯一索引保障全链路严格幂等与防重复解冻）
create table if not exists user_quota_ledger (
    id              bigserial    primary key,
    user_id         bigint       not null references users (id),
    resource_code   varchar(32)  not null default 'LLM_TOKEN',
    biz_no          varchar(96)  not null,                   -- 幂等键：INIT:LLM_TOKEN:u:{uid} / FREEZE:TURN:{tid} / SETTLE:TURN:{tid} / RELEASE:TURN:{tid} / GRANT:...
    freeze_biz_no   varchar(96),                             -- 仅 SETTLE / RELEASE 填写对应 FREEZE 的 biz_no，数据库硬保证每笔冻结最多终结一次
    action_type     varchar(16)  not null,                   -- GRANT / FREEZE / SETTLE / RELEASE / ADJUST
    amount          bigint       not null,                   -- 主变动额（GRANT/ADJUST=总量增减，FREEZE=冻结额，SETTLE=实扣额，RELEASE=释放额）
    released_frozen bigint       not null default 0,         -- SETTLE/RELEASE 解冻的冻结额（保证纯流水可 100% 还原三列对账）
    available_after bigint       not null,                   -- 变动后可用余额快照（total - used - frozen，允许结算轻微负值）
    remark          varchar(255),
    created_at      timestamptz  not null default now()
);

create unique index if not exists uk_quota_ledger_biz_no
    on user_quota_ledger (biz_no);
create unique index if not exists uk_quota_ledger_freeze_close
    on user_quota_ledger (freeze_biz_no)
    where freeze_biz_no is not null;
create index if not exists idx_quota_ledger_user_time
    on user_quota_ledger (user_id, resource_code, created_at desc, id desc);

-- 4. 用户自定义模型供应商表（第一版支持 OPENAI_COMPAT 与 ANTHROPIC，API Key AES-256-GCM 加密存储）
create table if not exists user_model_provider (
    id                 bigserial    primary key,
    user_id            bigint       not null references users (id),
    provider_code      varchar(64)  not null,                -- 小写字母开头的唯一标识，如 acme-gateway
    display_name       varchar(64)  not null,                -- 展示名称
    protocol           varchar(32)  not null,                -- OPENAI_COMPAT / ANTHROPIC
    base_url           varchar(512) not null,                -- 自定义 API 地址（保存与调用前强 SSRF 校验 + 尾路径归一化）
    api_key_ciphertext text         not null,                -- AES-256-GCM 密文（Base64）
    api_key_iv         varchar(64)  not null,                -- 12 字节随机 IV（Base64）
    api_key_masked     varchar(32)  not null,                -- 脱敏展示，如 sk-****a1b2
    models             jsonb        not null default '[]',   -- [{id, label, supportsThinking}]（窗口默认统一 1M）
    enabled            boolean      not null default true,
    delete_flag        smallint     not null default 0,
    created_at         timestamptz  not null default now(),
    updated_at         timestamptz  not null default now()
);

create unique index if not exists uk_user_provider_code
    on user_model_provider (user_id, provider_code)
    where delete_flag = 0;
create index if not exists idx_user_provider_user
    on user_model_provider (user_id, updated_at desc)
    where delete_flag = 0;

-- 5. 存量老用户幂等回填 5M 默认配额（1 级 STANDARD）及初始流水
insert into user_quota (user_id, resource_code, quota_tier, total_amount, frozen_amount, used_amount)
select u.id, 'LLM_TOKEN', 1, 5000000, 0, 0
  from users u
 where u.delete_flag = 0
on conflict (user_id, resource_code) do nothing;

insert into user_quota_ledger (user_id, resource_code, biz_no, action_type, amount, released_frozen, available_after, remark)
select q.user_id,
       q.resource_code,
       'INIT:' || q.resource_code || ':u:' || q.user_id,
       'GRANT',
       q.total_amount,
       0,
       (q.total_amount - q.used_amount - q.frozen_amount),
       '存量用户初始化默认配额'
  from user_quota q
 where q.resource_code = 'LLM_TOKEN'
on conflict (biz_no) do nothing;

commit;
```

> **群聊服务号 0 级自动对齐**：应用启动 `ApplicationReadyEvent` 时，若配置了 `webagent.channel.group-bot-user-id`，由 `UserQuotaService.ensureGroupBotUnlimited()` 幂等将其 `LLM_TOKEN` 配额初始化/升级为 `quota_tier = 0`（`UNLIMITED`），零人工漏配风险。

---

### 模块 M2：通用资源配额引擎与轮次计费闭环

#### 3.2.1 新增配置与枚举
- **`WebAgentProperties.Quota`**（挂载到 `webagent.quota.*`，同步更新 `application.yaml` 与 `deploy/.env.example`）：
  ```yaml
  webagent:
    quota:
      default-freeze-tokens: ${WEBAGENT_QUOTA_DEFAULT_FREEZE_TOKENS:50000}
      min-required-tokens: ${WEBAGENT_QUOTA_MIN_REQUIRED_TOKENS:1000}
      cache-read-discount: ${WEBAGENT_QUOTA_CACHE_READ_DISCOUNT:0.2}
      step-overdraft-buffer-tokens: ${WEBAGENT_QUOTA_STEP_OVERDRAFT_BUFFER_TOKENS:50000}
      tier-defaults:
        "1": ${WEBAGENT_QUOTA_TIER1_TOKENS:5000000}
        "2": ${WEBAGENT_QUOTA_TIER2_TOKENS:50000000}
  ```
- **新增枚举（`common/enums/`）**：
  - `QuotaResourceEnum`：`LLM_TOKEN("LLM_TOKEN", "模型 Token")`（后续新增资源零改引擎代码）；
  - `QuotaTierEnum`：`UNLIMITED(0, "无限额度")`、`STANDARD(1, "普通用户")`、`PRO(2, "高级会员")`；
  - `QuotaActionTypeEnum`：`GRANT`、`FREEZE`、`SETTLE`、`RELEASE`、`ADJUST`；
  - `ErrorCodeEnum` 新增：
    - `QUOTA_INSUFFICIENT(30003, HttpStatus.PAYMENT_REQUIRED, "平台免费 Token 配额已用尽，可在设置中配置自有模型 API Key 继续使用")`
    - `PROVIDER_URL_INVALID(30004, HttpStatus.BAD_REQUEST, "模型供应商 API 地址不合法或命中内网安全拦截")`
    - `PROVIDER_LIMIT_EXCEEDED(30005, HttpStatus.BAD_REQUEST, "自定义模型供应商数量已达上限")`
    - `PROVIDER_CONNECT_FAILED(50005, HttpStatus.BAD_GATEWAY, "模型供应商连通性检测失败")`

#### 3.2.2 统一入参 DTO 与强一致领域服务（完全去 `Turn` 化）
- **单一通用操作 DTO（`model/dto/QuotaOperationDTO.java`，纯 POJO，取代 5 个碎片 Param 类）**：
  - `Long userId`
  - `String resourceCode`（空时默认 `LLM_TOKEN`）
  - `String bizNo`（本次操作幂等键，如 `FREEZE:TURN:207` / `SETTLE:TURN:207` / `RELEASE:TURN:207` / `GRANT:...`；对外接口留空时由服务端自动生成）
  - `String freezeBizNo`（仅 `settle` / `release` 关联原冻结幂等键）
  - `Long amount`（`freeze`=预冻结额、`settle`=实扣额、`grant`=增减差值可正可负、`release` 可空）
  - `Long minRequiredAmount`（仅 `freeze` 残额兜底最低门槛，空时取配置默认 `1_000`）
  - `Integer quotaTier`（仅 `changeTier` 填目标等级 `0/1/2`）
  - `Boolean syncBaseline`（仅 `changeTier` 填是否升级自动补齐基线，默认 `true`）
  - `String remark`（流水备注）
- **核心类清单**：
  - `model/po/UserQuotaPO.java`、`model/po/UserQuotaLedgerPO.java`
  - `mapper/UserQuotaMapper.java`（含 `insertIgnore(po)` `ON CONFLICT (user_id, resource_code) DO NOTHING` 与 `selectForUpdate(userId, resourceCode)`）
  - `mapper/UserQuotaLedgerMapper.java`（含 `insertIgnore(po)` `ON CONFLICT DO NOTHING`，返回受影响行数 `0/1` 作为幂等抢占凭据）
  - `model/dto/QuotaOperationDTO.java`、`model/dto/QuotaFreezeResultDTO.java`（`actualFrozen`、`availableAfter`、`bypassed`、`bizNo`）
  - `model/vo/UserQuotaVO.java`、`model/vo/QuotaLedgerItemVO.java`、`model/vo/QuotaLedgerPageVO.java`
  - `manager/UserQuotaManager.java`（收口双表 CRUD、PostgreSQL 安全 `ON CONFLICT DO NOTHING` 懒建账户、行锁读取、`biz_no`/`freeze_biz_no` 查询）
  - `service/UserQuotaService.java` & `service/impl/UserQuotaServiceImpl.java`
  - `controller/QuotaController.java`（`/api/quotas`）

- **核心事务语义（全写方法 `@Transactional(rollbackFor = Exception.class)`）**：
  1. **PostgreSQL 事务防 `25P02` 中止双保险铁律**：PostgreSQL 事务内一旦抛出唯一键冲突 `23505`，即使 Java 层 `try-catch` 吞掉异常，PG 也会将整个事务标记为 `aborted (25P02)` 导致后续 SQL 全部失败。因此：
     - `user_quota` 懒初始化严格走 `INSERT ... ON CONFLICT (user_id, resource_code) DO NOTHING`；
     - `user_quota_ledger` 写入严格走 `INSERT ... ON CONFLICT DO NOTHING`（同时覆盖 `uk_quota_ledger_biz_no` 与 `uk_quota_ledger_freeze_close`），**先锁 `user_quota` 行（统一锁顺序杜绝死锁）→ 再 `insertIgnore` 流水 → 仅当 `inserted == 1` 才 `UPDATE user_quota`**，`inserted == 0` 直接无痛幂等返回，零 `25P02` 风险！
  2. **`initAccount(Long userId, QuotaResourceEnum resource, QuotaTierEnum tier)`**：
     - 挂入 `UserAccountManager.insertUser(dto)` 同一注册事务链路（邮箱注册 + GitHub/QQ OAuth 静默注册全覆盖）；
     - 幂等写入 `user_quota`（1 级默认 `5_000_000`，0 级设 `0`）与 `INIT:{resource}:u:{userId}` 流水。
  3. **`freeze(QuotaOperationDTO op)`**：
     - 先查 `findLedgerByBizNo(op.getBizNo())` → 存在则幂等返回历史冻结额；
     - `ensureAccountExists`（`ON CONFLICT DO NOTHING`）后 `selectForUpdate(userId, resourceCode)`；
     - 若 `quota.getQuotaTier() == 0`（`UNLIMITED`）→ 直接返回 `bypassed = true, actualFrozen = 0`（不写流水）；
     - 计算 `available = total - used - frozen`；若 `available < minRequired`（默认 `1_000`）→ 抛 `ErrorCodeEnum.QUOTA_INSUFFICIENT`；
     - **残额兜底**：`actualFrozen = Math.min(op.getAmount(), available)`；
     - 更新 `frozen_amount += actualFrozen, version += 1`，插 `FREEZE` 流水（`amount = actualFrozen, released_frozen = 0, available_after = available - actualFrozen`）。
  4. **`settle(QuotaOperationDTO op)`**：
     - 先查 `findLedgerByBizNo(op.getBizNo())` 或 `findLedgerByFreezeBizNo(op.getFreezeBizNo())` → 已终结直接幂等返回；
     - 查原 `FREEZE` 流水获取精确 `frozenAmount`（若原 `FREEZE` 不存在说明为 `UNLIMITED` 或 `BYOK`，安全无操作）；
     - `selectForUpdate` → `frozen_amount = Math.max(0, frozen - frozenAmount)`、`used_amount = used + actualAmount`、`version += 1`；
     - 插入 `SETTLE` 流水（`freeze_biz_no = op.getFreezeBizNo()`, `amount = actualAmount`, `released_frozen = frozenAmount`, `available_after = total - used' - frozen'`），由 `uk_quota_ledger_freeze_close` 在库层硬防并发重复解冻。
  5. **`release(QuotaOperationDTO op)`**：
     - 先查 `findLedgerByFreezeBizNo(op.getFreezeBizNo())` → 已终结直接幂等返回；
     - 查原 `FREEZE` 流水获取 `frozenAmount` → `selectForUpdate` → `frozen_amount = Math.max(0, frozen - frozenAmount)`、`version += 1` → 插 `RELEASE` 流水。
  6. **`grant(QuotaOperationDTO op)`**：
     - 幂等校验 `bizNo` → `ensureAccountExists` + `selectForUpdate` → `newTotal = Math.max(0, total + op.getAmount())` → 插 `GRANT`（`delta > 0`）或 `ADJUST`（`delta < 0`）流水。
  7. **`changeTier(QuotaOperationDTO op)`**：
     - `ensureAccountExists` + `selectForUpdate` → 更新 `quota_tier = targetTier.getCode()`；
     - **升级自动补齐**：当 `targetTier != UNLIMITED` 且目标基线 `tierBaseline > currentTotal` 且 `!Boolean.FALSE.equals(op.getSyncBaseline())` 时，自动补齐 `delta = tierBaseline - currentTotal`（`total_amount = tierBaseline`）并记 `GRANT` 流水；
     - **降级不倒扣**：2→1 或 0→1 仅修改 `quota_tier`（若 0→1 且当前 `total_amount == 0`，补齐至 1 级基线 5M），绝不倒扣已有额度。
  8. **预留扩展方法**：`int releaseStaleFreezes(Duration olderThan)`（供后期对接 XXL-JOB 定时巡检，本期不挂定时调度）。

#### 3.2.3 轮次生命周期集成与 0.2x 缓存折算
- **计费 Token 纯工具（`QuotaBillingUtils.calculateBilledTokens`）**：
  ```java
  long uncachedInput = Math.max(0L, (long) promptTokens - Math.max(0L, cachedTokens));
  long discountedCache = Math.round(Math.max(0L, cachedTokens) * cacheReadDiscount); // 默认 0.2
  return uncachedInput + discountedCache + Math.max(0L, completionTokens);
  ```
- **`TurnServiceImpl.launchTurn`（`TransactionTemplate` 极短纯 DB 事务，杜绝自调用陷阱与长持行锁）**：
  1. **事务外**：调用 `userAccountManager.findActiveUserById(userId)` 拿当前用户及 `defaultModelRef`，解析本轮 `ResolvedModel`（确定 `platformManaged`：`PLATFORM` vs `BYOK`），读 `beforeContextSize` 与 `siteId`；
  2. **极短纯 DB 事务（`TransactionTemplate`，零 Redis/HTTP）**：
     - `insertRunningTurn(...)` 拿 `turnId`（复用 `uk_turn_active`）；
     - 若 `platformManaged == true`：调用 `userQuotaService.freeze(QuotaOperationDTO.builder().userId(...).resourceCode("LLM_TOKEN").bizNo("FREEZE:TURN:" + turnId).amount(defaultFreezeTokens).minRequiredAmount(minRequiredTokens).remark("对话轮次预冻结").build())`；若抛 `QUOTA_INSUFFICIENT`，事务整体回滚，**绝不残留孤儿 `chat_turn` 或用户消息**；
     - `persistUserMessage(...)`；
  3. **事务外**：发布 Redis `TURN_START` 帧、`activeRegistry.register` 并提交 `turnExecutor.submit(...)`；若遭遇 `RejectedExecutionException`，立即 `catch` 调 `userQuotaService.release(...)` 并置轮次 `ERROR`；
  4. **零 DB 查询步级防穿仓止损（长 Task 保护）**：利用 `freeze` 返回的 `QuotaFreezeResultDTO` 在内存计算单轮硬上限：
     `maxAllowedInTurn = freezeResult.actualFrozen() + Math.max(0L, freezeResult.availableAfter()) + stepOverdraftBufferTokens`；
     每当 `MODEL_CALL_END` 步数递增且 `platformManaged && !bypassed`，若 `billedSoFar > maxAllowedInTurn`，立即调用 `state.requestStop()` 并推送中文提示「平台免费 Token 配额已用尽，已自动停止当前任务，可在设置中配置自有模型 API Key 继续使用」；
  5. **`finalizeTurn`**：在 `finally` 中（`platformManaged && !bypassed`）：算出真实 `billedTokens`，`> 0` 调 `settle(...)`，`== 0` 调 `release(...)`；
  6. **`TurnPersistenceManager.reconcileOrphanTurns()`**：启动自愈前先查出滞留 `RUNNING` 的 `(id, userId)` 列表，更新为 `ERROR(PROCESS_RESTART)` 后逐条调用 `userQuotaService.release(...)`（幂等且对 BYOK / 0 级无限自动 no-op）；
  7. **IM 私聊配额不足友好文案**：`ChannelIngressServiceImpl` 捕获 `ErrorCodeEnum.QUOTA_INSUFFICIENT` 时向飞书/QQ 私聊回复友好中文提示，引导至 Web 设置页配置自有 API Key。

- **通用配额对外 API（`controller/QuotaController.java`，`/api/quotas`）**：
  - 全体登录用户可用：
    - `GET /api/quotas/me?resourceCode=LLM_TOKEN` → `UserQuotaVO`
    - `GET /api/quotas/me/ledger?resourceCode=LLM_TOKEN&page=1&size=20` → `QuotaLedgerPageVO`
  - `AdminRoleInterceptor` 守卫（零 `Admin` 类名前缀）：
    - `POST /api/quotas/tier`（`@RequestBody QuotaOperationDTO`）→ `UserQuotaVO`
    - `POST /api/quotas/grant`（`@RequestBody QuotaOperationDTO`）→ `UserQuotaVO`
    - `GET /api/quotas/ledger?userId=&resourceCode=LLM_TOKEN&page=1&size=20` → `QuotaLedgerPageVO`

---

### 模块 M3：自定义模型供应商（OpenAI 兼容 + Anthropic）

#### 3.3.1 依赖与公共安全底座
- **`pom.xml`** 新增官方扩展：
  ```xml
  <dependency>
      <groupId>io.agentscope</groupId>
      <artifactId>agentscope-extensions-model-anthropic</artifactId>
      <version>${agentscope.version}</version>
  </dependency>
  ```
- **抽离公共 SSRF 防护工具 `common/util/PublicUrlGuardUtils.java`**：
  - 从 [ExternalAvatarHttpClient.java](file:///d:/java_IdeaProjects/web-agent/src/main/java/com/mcc/webagent/rpc/http/ExternalAvatarHttpClient.java#L166-L206) 抽离 `validatePublicHttpsUri(String rawUrl)`，强制公网 `https://` + 拦截回环/私网/链路本地/CGNAT/IPv6 ULA，`ExternalAvatarHttpClient` 与 `UserModelProviderServiceImpl` 共同复用（**不设私网放行开关**）；
  - 内置 `normalizeProviderBaseUrl(ModelProtocolEnum protocol, String rawUrl)`：自动去除多余尾斜杠及用户误贴的 `/chat/completions`、`/v1/messages` 等子路径，显著降低配置报错率。
- **新增加密工具 `common/util/AesGcmCryptoUtils.java`**：
  - 配置项 `webagent.security.crypto-secret`（环境变量 `WEBAGENT_CRYPTO_SECRET`，未单配时基于 `jwt.secret` 域分离派生并打印启动 `WARN`）；
  - 纯 JDK `AES/GCM/NoPadding`（12B 随机 IV + 128-bit Tag），提供 `encrypt` / `decrypt` / `maskApiKey`（如 `sk-****a1b2`）。

#### 3.3.2 供应商管理 CRUD 与连通性探测
- **枚举**：`ModelProtocolEnum`（`OPENAI_COMPAT("openai_compat")`、`ANTHROPIC("anthropic")`）
- **核心类**：
  - `model/po/UserModelProviderPO.java`、`mapper/UserModelProviderMapper.java`
  - `model/dto/ProviderModelItemDTO.java`（纯 POJO：`id`、`label`、`supportsThinking`；上下文窗口统一默认 `1M` 无需用户手填）
  - `model/request/SaveModelProviderRequest.java`（`@Valid` 校验：`id` 可选编辑、`providerCode` 匹配 `^[a-z][a-z0-9_-]{1,63}$`、`displayName`、`protocol`、`baseUrl`、`apiKey` 新增必填/编辑留空保原密文、`models` 非空且单供应商上限 50 个、`enabled`）
  - `model/request/DeleteModelProviderRequest.java`、`model/request/TestModelProviderRequest.java`
  - `model/vo/ModelProviderVO.java`（仅返回 `apiKeyMasked`，绝不回传密文/明文）、`model/vo/AvailableModelsVO.java`（返回 `defaultModelRef` + `platformDefault` + 用户已启用供应商分组模型列表）
  - `manager/UserModelProviderManager.java`、`service/UserModelProviderService.java` & `UserModelProviderServiceImpl.java`
  - `controller/ModelProviderController.java`：
    - `GET /api/model-providers`
    - `POST /api/model-providers/save`（单用户上限 20 个供应商防滥用）
    - `POST /api/model-providers/delete`（逻辑删除；若用户当前 `default_model_ref` 指向该供应商，自动回退 `platform`）
    - `POST /api/model-providers/test`（支持传已存 `providerId` 或未保存表单参数，校验 SSRF 后用对应协议发 1 条 `maxTokens=16` 探针请求，15s 超时返回 `latencyMs` 与错误摘要）
    - `GET /api/models/available`

#### 3.3.3 运行时动态切模型与跨协议隔离
1. **`ModelFactory` 扩展**：
   - `ResolvedModel` 扩展字段：`ModelProtocolEnum protocol`、`boolean platformManaged`、`boolean supportsThinking`、`String modelRef`；
   - 新增 `resolveForTurn(Long userId, ModelSlotEnum defaultSlot, String requestedModelRef, String userDefaultModelRef)`：
     - 解析优先级：`requestedModelRef` → `userDefaultModelRef` → 平台 `defaultSlot`；
     - 命中自定义 `provider:{providerId}:{modelId}` 时校验归属 `userId`、未删除、已启用、模型存在，解密 `apiKey` 后从有界 `ExpiringCache<String, Model>`（上限 256，TTL 30m，Key=`providerId:updatedAtEpoch:modelId`）获取或构造：
       - `OPENAI_COMPAT`：`OpenAIChatModel.builder().apiKey(key).baseUrl(url).modelName(modelId).contextWindowSize(DEFAULT_CONTEXT_WINDOW).stream(true).build()`；
       - `ANTHROPIC`：`AnthropicChatModel.builder().apiKey(key).baseUrl(url).modelName(modelId).contextWindowSize(DEFAULT_CONTEXT_WINDOW).stream(true).build()`（实施时以 `javap` 核对 `2.0.5` `AnthropicChatModel.Builder` 精确签名与 `baseUrl` 语义）；
     - 上下文窗口统一沿用默认 **`1,000,000`（1M）**，不随用户自定义模型分档拆分。
2. **新增无状态 `ModelRoutingMiddleware implements MiddlewareBase`（`order = 10`）**：
   - 从 `RuntimeContext` 读取 `TurnResolvedModel`，若与 `input.model()` 不同则替换为 `new ModelCallInput(input.messages(), input.tools(), input.options(), targetModel)`。
3. **升级 `TurnOptionsMiddleware`（`order = 1`，跨协议参数隔离）**：
   - `platformManaged == true`：维持现有百炼 `enable_thinking` + `enable_search` + `search_options`；
   - `platformManaged == false && protocol == OPENAI_COMPAT`：**剥离百炼私有 `enable_search` / `search_options`**（防第三方 OpenAI/DeepSeek/OpenRouter 报 400），联网由 `web_fetch` 承接；
   - `platformManaged == false && protocol == ANTHROPIC`：剥离全部百炼私有 body 参数，仅在 `enableThinking && supportsThinking` 时映射 Anthropic 原生思考配置。
4. **`HarnessAgentExecutor` 保持零膨胀单例缓存**：
   - 原 `AgentCacheKey(mode, profileKey)` 与默认 `1M`（70% = `700K`）压缩基线保持不变（若极少数小窗口模型偶发溢出，由 `CompactionMiddleware` 原生溢出应急压缩兜底）；
   - `RequestContextMiddleware`（`order = -100`）**零改造**，自动采集切后模型真实名与默认 1M 窗口。
5. **`PptLlmClient` 适配**：增加接收可选 `ModelFactory.ResolvedModel overrideModel` 重载，PPT 模式经 `PptRunContext` 透传用户选定模型。

---

### 模块 M4：通用用户管理与账号即时封禁（去 `Admin` 前缀）

严格遵循全库去 `Admin` 前缀规范，将通用用户管理收敛到 `UserController`（`/api/users`）与 `UserService`，并通过 [WebMvcConfig.java](file:///d:/java_IdeaProjects/web-agent/src/main/java/com/mcc/webagent/config/WebMvcConfig.java) 中 `AdminRoleInterceptor` 统一做实时 RBAC 拦截：

```java
registry.addInterceptor(adminRoleInterceptor)
        .addPathPatterns(
                "/api/admin/**",
                "/api/skills/**",
                "/api/users",
                "/api/users/status",
                "/api/quotas/tier",
                "/api/quotas/grant",
                "/api/quotas/ledger")
        .excludePathPatterns("/api/skills/available");
```

- **新增接口（`UserController`）**：
  - `GET /api/users?q=&tier=&status=&page=1&size=20` → `UserPageVO`（条目 `UserSummaryVO`：基础资料 + 角色 + 状态 + 配额 `quotaTier / totalAmount / frozenAmount / usedAmount / availableAmount` + 注册/最后登录时间）
  - `POST /api/users/status` → `UpdateUserStatusRequest(userId, status)` → 启用/禁用用户账号（**安全防锁死**：禁止禁用自己，禁止禁用最后一个活跃 `ADMIN` 账号）
  - `POST /api/users/model-preference`（普通登录用户可访，不加 `AdminRoleInterceptor`）→ `UpdateModelPreferenceRequest(modelRef)` → 校验归属权与启用态后更新 `users.default_model_ref`
- **禁用账号即时生效修复（[AuthTokenInterceptor.java](file:///d:/java_IdeaProjects/web-agent/src/main/java/com/mcc/webagent/config/AuthTokenInterceptor.java)）**：
  - 当前 `AuthTokenInterceptor` 为纯无状态 JWT 验签，未校验 `users.status`，会导致被禁用账号在 7 天 JWT 有效期内仍可调用全部接口；
  - 改造：在 `AuthTokenInterceptor.preHandle` 解析出 `userId` 后调用 `userAccountManager.findActiveUserById(userId)`（主键单行查询 `< 0.5ms`，与 `AdminRoleInterceptor` 同级一致性），保证禁用账号全站即时失效返回 `403 USER_DISABLED`。

---

### 模块 M5：前端统一固定尺寸设置中心 + 模型切换 + Skills 交互重构

#### 3.5.1 重构 `ProfileDialog.vue` 为固定尺寸左右分栏设置中心（对齐图 1 & 图 5）
- **容器布局**：
  - 桌面端固定稳定尺寸：`w-[min(94vw,56rem)] h-[min(86vh,42rem)]`（约 `896 × 672px`，小屏自适应 `w-[95vw] h-[90vh]` 顶部横向滚动导航），**切换任意面板弹窗零抖动**；
  - `ProfileTab` 类型：`'profile' | 'security' | 'models' | 'memory' | 'usage' | 'skills' | 'users'`；
  - 左侧分组导航（`w-52 shrink-0 border-r`）：
    - **账号**：`账号与配额`（`profile`）、`账号安全`（`security`）
    - **智能体与模型**：`模型供应商`（`models`）、`长期记忆`（`memory`）、`用量统计`（`usage`）
    - **平台管理**（仅 `isAdmin` 可见）：`技能仓库`（`skills`）、`用户管理`（`users`）
- **新增 / 抽离子面板组件**：
  1. **`AccountQuotaCard.vue`**（嵌入 `profile` 面板下方，对标图 1 余额卡片）：
     - 展示配额等级徽标（无限 / 普通 5M / 会员 50M）、可用 Token 大字、三段式进度条（已扣减 / 已冻结 / 剩余）、0.2x 缓存折扣提示；
     - 快捷按钮：「查看流水」（切至 `usage` 流水视图）、「配置自有 API」（切至 `models` 面板）。
  2. **`ModelProviderPanel.vue`**（`models` 面板，1:1 对标图 2 DeepSeek Harness）：
     - 顶部「平台默认模型（走免费配额）」卡片 + 用户已配置供应商卡片列表（名称、`自定义` 徽标、协议标签 `OpenAI` / `Anthropic`、模型数、启用开关、测试、编辑、删除）；
     - 底部双模式添加卡片：「常用第三方预设」（DeepSeek / OpenAI / Anthropic / OpenRouter / 硅基流动 / 月之暗面 / 智谱，自动预填协议与 URL 并生成默认 `providerCode`）｜「自定义模型 API」（`Provider ID`、`显示名称`、`API 协议` 下拉 `OpenAI Chat Completions` / `Anthropic Messages`、`API 地址`、`API 密钥`、模型清单增删含 `模型 ID / 展示名 / 思考开关` + 「测试连接」+「保存提供商」）。
  3. **`SkillManagerPanel.vue`**（`skills` 面板）：
     - 从 [SkillManagerModal.vue](file:///d:/java_IdeaProjects/web-agent/frontend/src/components/SkillManagerModal.vue) 抽离内部主体直接内嵌右侧，移除独立 `<dialog>` 壳，删除 [Sidebar.vue](file:///d:/java_IdeaProjects/web-agent/frontend/src/components/Sidebar.vue#L815-L826) 左下角 `skill-manager-entry-btn` 与 [WorkspaceView.vue](file:///d:/java_IdeaProjects/web-agent/frontend/src/views/WorkspaceView.vue) 中独立 `<SkillManagerModal />`。
  4. **`UserUsagePanel.vue`**（`usage` 面板扩展）：
     - 增加轻量切换：「每日用量趋势」（保留 `v0.9.0` 完整图表）｜「配额变动流水」（分页展示 `GRANT / FREEZE / SETTLE / RELEASE / ADJUST` 明细与余额快照）。
  5. **`UserManagementPanel.vue`**（`users` 面板，仅 `isAdmin` 可见，零 `Admin` 前缀）：
     - 搜索框（昵称/邮箱/ID）+ 等级筛选（全部 / 0 无限 / 1 普通 / 2 会员）+ 状态筛选；
     - 行内操作：调级弹层（选 0/1/2 级 + 默认勾选升级自动补齐基线）、增减配额弹层（支持快捷芯片 `+1M` / `+5M` / `+10M` / 自定义正负数 + 备注）、配额流水查看抽屉、账号启用/禁用切换。

#### 3.5.2 `Composer.vue` 改造（修复图 3 Skills 平铺 + 新增 DSH 风格模型选择器）
1. **修复图 3 Skills 平铺 Tooltip**：
   - 删除 [Composer.vue](file:///d:/java_IdeaProjects/web-agent/frontend/src/components/Composer.vue#L621) 原生 `:title`；
   - 改为 `<button>` 触发原生 Top Layer `popover="auto"`（遵循 Modern Web Guidance，复用 `@supports (position-area: block-start)` + 回退定位）：固定宽 `w-72`、最大高 `max-h-60 overflow-y-auto`，每项仅「`Sparkles` 图标 + 技能名 + 1 行截断简介」，管理员底部附「前往技能仓库 →」快捷跳转。
2. **新增 DSH 风格紧凑模型选择器 `ModelSelectorPopover.vue`**（挂入 `Composer.vue` 发送按钮左侧）：
   - 展示当前模型短名（如 `Qwen4 Max` 或 `Magpie · claude-sonnet-4-5`，自定义模型带轻量徽标）；
   - 点击弹出 Top Layer `popover="auto"` 分组菜单：
     - 分组 1：`平台默认`（附剩余可用配额简标如 `剩余 4.82M`，无限等级显示 `无限额度`）；
     - 分组 2：`我的自定义模型`（按供应商分组，标注 `免配额`）；
     - 底部入口：「+ 管理模型供应商」一键打开设置弹窗并切至 `models` Tab；
   - 切换后立即调用 `POST /api/users/model-preference` 持久化至 `users.default_model_ref` 并更新前端 store；`submitTurn` 同步携带 `modelRef`；
   - 若发送时返回 `QUOTA_INSUFFICIENT (402)`，在 `Composer.vue` 错误横幅提供一键按钮「配置自有模型 API」直接跳转设置弹窗 `models` Tab。

---

### 模块 M6：自动化测试与文档同步清单

1. **后端单测（`mvn test -DargLine="-Duser.timezone=Asia/Shanghai"`）**：
   - `UserQuotaServiceImplTest`：注册初始化 5M、默认 50K 固定预冻结、残额兜底（8K 余额冻 8K）、不足 1K 拦截、0 级无限旁路、结算 0.2x 缓存折扣多退少补、轻穿仓不卡冻结锁、`bizNo` 与 `freezeBizNo` 幂等防重、异常全额释放、升级自动补齐与降级不倒扣；
   - `AesGcmCryptoUtilsTest` & `PublicUrlGuardUtilsTest`：随机 IV 加密解密、篡改鉴权失败、脱敏格式、非 HTTPS/内网/回环/CGNAT/云元数据 `169.254.169.254` 硬拦截、`normalizeProviderBaseUrl` 尾路径清洗；
   - `UserModelProviderServiceImplTest`：CRUD、编辑留空保原密文、删除自动重置默认模型、20 上限校验、跨用户越权防护；
   - `ModelRoutingMiddlewareTest` & `TurnOptionsMiddlewareTest`：动态替换 `input.model()`、`RequestContextMiddleware` 零改自动采到切换模型窗口、自定义 OpenAI/Anthropic 剥离百炼私有参数；
   - `UserManageAndAuthLockoutTest`：用户分页筛选、状态启停即时阻断既有 JWT、防自禁与防禁唯一管理员；
   - `TurnServiceQuotaIntegrationTest`：PLATFORM `TransactionTemplate` 冻结回滚零孤儿、步级止损、结算/释放闭环、BYOK 跳过冻结、`reconcileOrphanTurns` 启动自愈。
2. **前端单测与构建（`pnpm run test && pnpm run build`）**：
   - `settingsDialog.spec.ts`：固定尺寸结构、Tab 切换、管理员可见「技能仓库」「用户管理」与普通用户权限隔离；
   - `modelProviderPanel.spec.ts`：预设填充、OpenAI/Anthropic 表单校验、脱敏 Key 留空更新、连通测试反馈；
   - `composerSkillsAndModel.spec.ts`：验证 Skills 胶囊**不再存在原生 `title` 平铺**、点击弹出精简 Popover、DSH 位置模型选择器切换并持久化偏好。
3. **文档与配置同步**：
   - 同步更新 `docs/schema.sql`、`docs/agent-architecture.md`、`src/main/resources/application.yaml`、`deploy/.env.example`。

---

## 4. 实施顺序建议（推荐分 2 个 Commit 落地）

1. **Commit 1（后端底座：M1 + M2 + M3 + M4）**：迁移 SQL → 通用配额引擎（`QuotaOperationDTO` + `QuotaController`）& 轮次计费闭环 → Anthropic 依赖 & 自定义供应商（加密/SSRF/动态切模型）→ 通用用户管理与禁用账号实时阻断 + 全量后端单测通过。
2. **Commit 2（前端体验与联调：M5 + M6）**：固定尺寸设置中心重构（账号与配额 / 模型供应商 / 技能仓库内嵌 / 用户管理）→ `Composer` Skills Popover 修复 & DSH 风格模型选择器 → 清理侧边栏零散入口 + 前后端全量测试与生产构建通过。
