-- =====================================================================
-- web-agent · PostgreSQL schema (PG 15+)
-- 设计文档：docs/agent-architecture.md（v4.2）+ docs/auth-rbac-oauth.md
--
-- 重要：AgentScope 的内部持久化表由官方扩展自动创建，**不要手写**：
--   · agentscope_store        ← PostgresBaseStore / JdbcBaseStore（workspace / MEMORY.md / sessions）
--   · agentscope_*_state      ← PostgresAgentStateStore / JdbcAgentStateStore（对话上下文/状态）
--   建表方式交由官方扩展管理；后续纳入 Flyway 时关闭自动建表，改用官方 DDL 快照。
--
-- =====================================================================
-- 【内测环境人工清库重建指引】（严禁在正式生产环境执行！切勿由代码自动执行！）
-- 清空重建后请同步清空宿主机站点目录：rm -rf /data/sites/*
-- 避免 users.id 从 1 重新自增导致串读历史记忆（agentscope_store）或历史静态站点。
--
-- -- 1) 删除全部业务表、RBAC/OAuth/用户表及旧 sys_user 表：
-- drop table if exists
--     ppt_deck, tool_call_log, deploy_version, artifact, site,
--     chat_message, chat_turn, chat_conversation,
--     user_oauth_identities, role_permissions, user_roles, permissions, roles,
--     users, sys_user,
--     agentscope_store
-- cascade;
--
-- -- 2) 动态删除 AgentScope 自动创建的 agentscope_*_state 表：
-- do $$
-- declare
--     r record;
-- begin
--     for r in (
--         select tablename from pg_tables
--         where schemaname = 'public' and tablename like 'agentscope_%_state'
--     ) loop
--         execute format('drop table if exists %I cascade', r.tablename);
--     end loop;
-- end $$;
-- =====================================================================

create extension if not exists pg_trgm;

-- =====================================================================
-- 0. 用户、RBAC 权限基础表与第三方 OAuth 身份表
--    约定：字符串字段采用精确 varchar(N)，逻辑删除统一使用 delete_flag (0=未删 1=已删)
-- =====================================================================

create table if not exists users (
    id             bigserial    primary key,
    email          varchar(255),                             -- 登录邮箱（入库统一 trim + lower），纯 OAuth/未来纯手机用户可空
    email_verified boolean      not null default false,      -- 邮箱是否已通过验证码或可信 OAuth 验证
    phone          varchar(32),                              -- 预留手机号登录账号（E.164 或 11 位标准化）
    phone_verified boolean      not null default false,      -- 手机号是否已验证
    password_hash  varchar(255),                             -- 加盐 PBKDF2 密码哈希（可空，纯 OAuth/免密用户暂未设密码）
    nickname       varchar(64)  not null,                    -- 前端展示昵称（允许重名与 Emoji）
    avatar_url        varchar(512),                             -- 头像完整访问 URL（优先本平台 MinIO）
    default_model_ref varchar(128),                             -- 用户默认模型偏好（null/'platform' 或 'provider:{id}:{modelId}'）
    status            smallint     not null default 1,          -- 1=正常 0=禁用
    delete_flag    smallint     not null default 0,          -- 逻辑删除标记：0=未删除 1=已删除（MyBatis-Plus @TableLogic）
    last_login_at  timestamptz,
    created_at     timestamptz  not null default now(),
    updated_at     timestamptz  not null default now()
);

create unique index if not exists uk_users_email
    on users (email)
    where email is not null and delete_flag = 0;

create unique index if not exists uk_users_phone
    on users (phone)
    where phone is not null and delete_flag = 0;

create index if not exists idx_users_status_active
    on users (status, created_at desc)
    where delete_flag = 0;

-- ---------------------------------------------------------------------
-- 0.1 roles —— 角色表
-- ---------------------------------------------------------------------
create table if not exists roles (
    id          bigserial    primary key,
    code        varchar(64)  not null,                       -- 角色唯一编码：USER / ADMIN
    name        varchar(64)  not null,                       -- 角色展示名称
    description varchar(255),
    status      smallint     not null default 1,             -- 1=启用 0=停用
    delete_flag smallint     not null default 0,             -- 0=未删除 1=已删除
    created_at  timestamptz  not null default now(),
    updated_at  timestamptz  not null default now()
);

create unique index if not exists uk_roles_code
    on roles (code)
    where delete_flag = 0;

-- ---------------------------------------------------------------------
-- 0.2 permissions —— 权限点表
-- ---------------------------------------------------------------------
create table if not exists permissions (
    id          bigserial    primary key,
    code        varchar(128) not null,                       -- 权限编码，如 admin:user:read
    name        varchar(64)  not null,
    resource    varchar(64)  not null,                       -- 资源模块，如 user / site / conversation
    action      varchar(32)  not null,                       -- 操作动作，如 read / write / delete / manage
    description varchar(255),
    delete_flag smallint     not null default 0,             -- 0=未删除 1=已删除
    created_at  timestamptz  not null default now(),
    updated_at  timestamptz  not null default now()
);

create unique index if not exists uk_permissions_code
    on permissions (code)
    where delete_flag = 0;

-- ---------------------------------------------------------------------
-- 0.3 user_roles —— 用户-角色关联表（代理主键 + 逻辑删除，支持回收后重新赋权）
-- ---------------------------------------------------------------------
create table if not exists user_roles (
    id          bigserial   primary key,
    user_id     bigint      not null references users (id),
    role_id     bigint      not null references roles (id),
    delete_flag smallint    not null default 0,              -- 0=未删除 1=已删除
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now()
);

create unique index if not exists uk_user_roles_active
    on user_roles (user_id, role_id)
    where delete_flag = 0;

create index if not exists idx_user_roles_role
    on user_roles (role_id)
    where delete_flag = 0;

-- ---------------------------------------------------------------------
-- 0.4 role_permissions —— 角色-权限关联表
-- ---------------------------------------------------------------------
create table if not exists role_permissions (
    id            bigserial   primary key,
    role_id       bigint      not null references roles (id),
    permission_id bigint      not null references permissions (id),
    delete_flag   smallint    not null default 0,            -- 0=未删除 1=已删除
    created_at    timestamptz not null default now(),
    updated_at    timestamptz not null default now()
);

create unique index if not exists uk_role_permissions_active
    on role_permissions (role_id, permission_id)
    where delete_flag = 0;

create index if not exists idx_role_permissions_perm
    on role_permissions (permission_id)
    where delete_flag = 0;

-- ---------------------------------------------------------------------
-- 0.5 user_oauth_identities —— 第三方 OAuth 身份绑定表（1:N）
-- ---------------------------------------------------------------------
create table if not exists user_oauth_identities (
    id                bigserial    primary key,
    user_id           bigint       not null references users (id),
    provider_family   varchar(32)  not null,                 -- 平台生态族：GITHUB / GITEE / WECHAT / FEISHU / QQ
    provider          varchar(32)  not null,                 -- 具体渠道：GITHUB / GITEE / WECHAT_OPEN / WECHAT_MINIAPP / FEISHU / QQ
    provider_app_id   varchar(128) not null default '',      -- 对应第三方应用 AppID/ClientID
    provider_user_id  varchar(128) not null,                 -- 第三方应用内用户唯一 ID（GitHub 数字 id、微信 openid 等）
    union_id          varchar(128),                          -- 同生态跨应用唯一 ID（微信 unionid / 飞书 union_id）
    provider_username varchar(128),                          -- 第三方账号名快照（如 GitHub login，展示用，非唯一键）
    provider_nickname varchar(128),                          -- 第三方昵称快照
    provider_avatar   varchar(512),                          -- 第三方头像快照
    provider_email    varchar(255),                          -- 第三方返回邮箱快照
    raw_profile       jsonb        not null default '{}',    -- 原始用户信息快照
    delete_flag       smallint     not null default 0,       -- 0=未删除 1=已删除（解绑走逻辑删除，允许后续重绑）
    last_login_at     timestamptz,
    created_at        timestamptz  not null default now(),
    updated_at        timestamptz  not null default now()
);

create unique index if not exists uk_oauth_provider_uid
    on user_oauth_identities (provider, provider_app_id, provider_user_id)
    where delete_flag = 0;

create unique index if not exists uk_oauth_user_provider
    on user_oauth_identities (user_id, provider, provider_app_id)
    where delete_flag = 0;

create index if not exists idx_oauth_family_union
    on user_oauth_identities (provider_family, union_id)
    where union_id is not null and delete_flag = 0;

create index if not exists idx_oauth_user_id
    on user_oauth_identities (user_id)
    where delete_flag = 0;

-- ---------------------------------------------------------------------
-- 0.6 user_quota & user_quota_ledger —— 通用用户资源配额与不可变流水账本
-- ---------------------------------------------------------------------
create table if not exists user_quota (
    id            bigserial    primary key,
    user_id       bigint       not null references users (id),
    resource_code varchar(32)  not null default 'LLM_TOKEN',
    quota_tier    smallint     not null default 1,           -- 0=无限(UNLIMITED) 1=默认(STANDARD:5M) 2=会员(PRO:50M)
    total_amount  bigint       not null default 5000000,
    frozen_amount bigint       not null default 0,
    used_amount   bigint       not null default 0,
    version       int          not null default 0,
    created_at    timestamptz  not null default now(),
    updated_at    timestamptz  not null default now(),
    constraint chk_user_quota_non_negative
        check (total_amount >= 0 and frozen_amount >= 0 and used_amount >= 0)
);

create unique index if not exists uk_user_quota_resource
    on user_quota (user_id, resource_code);
create index if not exists idx_user_quota_tier
    on user_quota (resource_code, quota_tier);

create table if not exists user_quota_ledger (
    id              bigserial    primary key,
    user_id         bigint       not null references users (id),
    resource_code   varchar(32)  not null default 'LLM_TOKEN',
    biz_no          varchar(96)  not null,
    freeze_biz_no   varchar(96),
    action_type     varchar(16)  not null,                   -- GRANT / FREEZE / SETTLE / RELEASE / ADJUST
    amount          bigint       not null,
    released_frozen bigint       not null default 0,
    available_after bigint       not null,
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

-- ---------------------------------------------------------------------
-- 0.7 user_model_provider —— 用户自定义模型供应商（BYOK：OPENAI_COMPAT / ANTHROPIC）
-- ---------------------------------------------------------------------
create table if not exists user_model_provider (
    id                 bigserial    primary key,
    user_id            bigint       not null references users (id),
    provider_code      varchar(64)  not null,
    display_name       varchar(64)  not null,
    protocol           varchar(32)  not null,                -- OPENAI_COMPAT / ANTHROPIC
    base_url           varchar(512) not null,
    api_key_ciphertext text         not null,                -- AES-256-GCM 密文（Base64）
    api_key_iv         varchar(64)  not null,                -- 12 字节随机 IV（Base64）
    api_key_masked     varchar(32)  not null,                -- 脱敏展示，如 sk-****a1b2
    models             jsonb        not null default '[]',   -- [{id, label, supportsThinking}]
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

-- 初始化基础角色（与部分唯一索引 uk_roles_code 严格匹配）
insert into roles (code, name, description) values
    ('USER',  '普通用户',   '默认注册用户角色'),
    ('ADMIN', '系统管理员', '管理后台最高权限角色')
on conflict (code) where delete_flag = 0 do nothing;

-- =====================================================================
-- 1. 会话、轮次与消息（模式绑定会话，支持一键派生新模式会话）
-- =====================================================================

create table if not exists chat_conversation (
    id                     bigserial   primary key,
    user_id                bigint      not null references users (id),
    -- agent_id 对应 AgentScope 状态域（如 chat / web-app / ppt-maker / deep-researcher）
    agent_id               text        not null default 'chat',
    -- mode 表示前端交互模式：chat / web_app（MVP）| ppt / deep_research（后期）
    mode                   text        not null default 'chat',
    -- 从已有对话分叉派生会话时，记录源会话 ID 与分叉锚点消息 ID
    parent_conversation_id bigint      references chat_conversation (id),
    fork_from_message_id   bigint,
    title                  text        not null default '新对话',
    session_id             text        not null,        -- = "chat-" + id，对应 RuntimeContext.sessionId
    source_channel         varchar(32) not null default 'web',
    source_scope           varchar(16) not null default 'dm',
    agent_user_key         varchar(128),
    last_message_at        timestamptz not null default now(),
    message_count          int         not null default 0,
    archived               boolean     not null default false,
    deleted                boolean     not null default false,
    created_at             timestamptz not null default now(),
    updated_at             timestamptz not null default now()
);

create unique index if not exists uk_conv_session on chat_conversation (session_id);
create index if not exists idx_conv_user_recent
    on chat_conversation (user_id, last_message_at desc)
    where deleted = false;

-- ---------------------------------------------------------------------
-- 1.1 chat_turn —— 一轮生成（并发闸门 + 冷热分离遥测账本 + 断线续传水位）
--     热事件流在 DurableRuntime 或 Redis Stream (turn:{id}:events, TTL 1h)
-- ---------------------------------------------------------------------
create table if not exists chat_turn (
    id                    bigserial   primary key,
    conversation_id       bigint      not null references chat_conversation (id),
    user_id               bigint      not null references users (id),
    mode                  text        not null default 'chat',    -- 与所属会话模式一致，便于按模式统计
    -- 状态预留 WAITING_INPUT，供后期 PPT 大纲确认 / DeepResearch Plan Mode HITL 使用
    status                text        not null default 'RUNNING', -- RUNNING / WAITING_INPUT / DONE / STOPPED / ERROR
    last_seq              int         not null default 0,         -- 已产出的最后一个事件序号（续传用）
    model_id              text,                                   -- 主推理模型 ID
    prompt_tokens         int         not null default 0,         -- 本轮汇总输入 token（含缓存读/写子集）
    completion_tokens     int         not null default 0,         -- 本轮汇总输出 token（含思考子集）
    cached_tokens         int         not null default 0,         -- 缓存读取 token（prompt_tokens 子集）
    cache_creation_tokens int         not null default 0,         -- 缓存写入 token（prompt_tokens 子集）
    reasoning_tokens      int         not null default 0,         -- 思考推理 token（completion_tokens 子集）
    step_count            int         not null default 0,         -- 本轮模型推理步数
    rewound               boolean     not null default false,     -- 是否已被 edit-last 回滚（每日账本保留，上下文锚点跳过）
    telemetry             jsonb,                                  -- 强类型单轮遥测与上下文快照（TurnTelemetryDTO）
    elapsed_ms            bigint,
    error_code            text,
    before_context_size   int,                                    -- 本轮执行前 AgentState.context.size() 水位（专供 edit-last 回滚切片）
    after_context_size    int,                                    -- 本轮执行后 AgentState.context.size() 水位（专供 fork 精确切片）
    created_at            timestamptz not null default now(),
    finished_at           timestamptz
);

-- 同一会话只允许一个活跃轮次（RUNNING 或等待人工确认 WAITING_INPUT）
create unique index if not exists uk_turn_active
    on chat_turn (conversation_id)
    where status in ('RUNNING', 'WAITING_INPUT');

create index if not exists idx_turn_conv on chat_turn (conversation_id, id desc);
create index if not exists idx_turn_user_time on chat_turn (user_id, created_at desc);

-- ---------------------------------------------------------------------
-- 1.2 chat_message —— UI 展示用（结构化 blocks），与 AgentState 刻意解耦
--     压缩/整理会改 AgentState，但绝不改前端展示的历史消息；
--     artifact 产物卡片也持久化进 blocks（type:"artifact"），刷新/切会话即可还原画布
-- ---------------------------------------------------------------------
create table if not exists chat_message (
    id              bigserial   primary key,
    conversation_id bigint      not null references chat_conversation (id),
    turn_id         bigint      references chat_turn (id),
    role            text        not null,               -- user / assistant / system / tool
    blocks          jsonb       not null default '[]',  -- [{type:text|thinking|tool_call|tool_result|status|artifact, ...}]
    text_preview    text,
    finish_reason   text,                               -- stop / interrupted / error
    inherited       boolean     not null default false, -- 是否为 Fork 克隆继承的历史消息
    created_at      timestamptz not null default now()
);

create index if not exists idx_msg_conv on chat_message (conversation_id, id desc);
create index if not exists idx_msg_turn on chat_message (turn_id);
create index if not exists idx_msg_preview_trgm on chat_message using gin (text_preview gin_trgm_ops);

-- =====================================================================
-- 2. 站点、通用产物索引与发布版本（一会话一应用：按 site_id 独立）
-- =====================================================================

create table if not exists site (
    id              bigserial   primary key,
    user_id         bigint      not null references users (id),
    conversation_id bigint      references chat_conversation (id),
    title           text        not null default '我的应用',
    -- 沙箱工作区标识：对应显式派生 sessionId = "webapp:site-" + id
    workspace_ref   text,
    -- 当前正式已发布版本号（对应磁盘原子软链 current -> v{n}）
    current_version int,
    -- 最新构建可预览版本号（对应不可变目录 v{n}）
    preview_version int,
    status          text        not null default 'EMPTY', -- EMPTY / BUILDING / READY / FAILED
    last_build_at   timestamptz,
    created_at      timestamptz not null default now(),
    updated_at      timestamptz not null default now()
);

-- 一会话对应唯一应用（不加 unique(user_id)，MVP 如需单用户站点数限额在业务层校验）
create unique index if not exists uk_site_conversation
    on site (conversation_id)
    where conversation_id is not null;
create index if not exists idx_site_user on site (user_id, updated_at desc);

-- ---------------------------------------------------------------------
-- 2.1 artifact —— 通用对象存储（MinIO）索引
--     兼容 web_app (site_dist/site_src) 与后期 ppt / deep_research 产物
-- ---------------------------------------------------------------------
create table if not exists artifact (
    id              bigserial   primary key,
    user_id         bigint      references users (id),
    conversation_id bigint      references chat_conversation (id),
    turn_id         bigint      references chat_turn (id),
    site_id         bigint      references site (id),
    -- site_dist / site_src / ppt_file / ppt_preview / research_report / upload / tool_offload
    kind            text        not null default 'site_dist',
    -- 流式生成支持先占位拿稳定 artifactId（GENERATING），上传 MinIO 后回填并置 READY
    status          text        not null default 'READY',  -- GENERATING / READY / FAILED
    title           text,
    bucket          text,                                  -- 流式生成占位期间可空，PG unique 允许多个 NULL
    object_key      text,                                  -- 上传完成后回填
    filename        text,
    content_type    text,
    size_bytes      bigint,
    sha256          text,
    meta            jsonb       not null default '{}',     -- 扩展元数据（如 version / slideCount / sourceCount）
    created_at      timestamptz not null default now(),
    unique (bucket, object_key)
);

create index if not exists idx_artifact_conv on artifact (conversation_id, created_at desc);
create index if not exists idx_artifact_site on artifact (site_id, created_at desc);
create index if not exists idx_artifact_user on artifact (user_id, created_at desc);

-- ---------------------------------------------------------------------
-- 2.2 deploy_version —— 站点版本历史（不可变预览 + 一键发布与回滚）
--     磁盘布局：/data/sites/{user_id}/{site_id}/v{n}/      （不可变产物，直承预览路由）
--               /data/sites/{user_id}/{site_id}/v{n}-src/  （不可变源码，供「代码」Tab 直读）
--               /data/sites/{user_id}/{site_id}/current -> v{m}（唯一原子软链，承接正式发布）
-- ---------------------------------------------------------------------
create table if not exists deploy_version (
    id              bigserial   primary key,
    site_id         bigint      not null references site (id),
    user_id         bigint      not null references users (id),
    turn_id         bigint      references chat_turn (id),
    version         int         not null,                  -- 递增序号，对应磁盘目录 v{n}
    content_hash    text        not null,                  -- dist/ 的 sha256，用于幂等校验
    status          text        not null default 'PENDING',-- PENDING / PREVIEW / ACTIVE / FAILED / ROLLED_BACK
    file_count      int,
    size_bytes      bigint,
    artifact_id     bigint      references artifact (id),  -- 指向 dist.tar.gz 归档
    src_artifact_id bigint      references artifact (id),  -- 指向 src.tar.gz 源码归档（<500KB）
    error_msg       text,
    created_at      timestamptz not null default now(),
    activated_at    timestamptz
);

create unique index if not exists uk_deploy_site_version on deploy_version (site_id, version);
create index if not exists idx_deploy_site_time on deploy_version (site_id, created_at desc);

-- =====================================================================
-- 3. 工具调用审计（支持多 Agent / 并行子 Agent 来源追踪）
-- =====================================================================

create table if not exists tool_call_log (
    id              bigserial   primary key,
    turn_id         bigint      references chat_turn (id),
    conversation_id bigint      references chat_conversation (id),
    user_id         bigint      references users (id),
    source          text        not null default 'main',   -- 调用来源（main / web-builder / 未来子 Agent）
    call_id         text,
    tool_name       text        not null,
    args            jsonb,
    status          text        not null,                  -- SUCCESS / ERROR / TIMEOUT
    output_chars    int         not null default 0,
    offloaded       boolean     not null default false,
    exit_code       int,                                   -- execute 类工具退出码
    cost_ms         bigint,
    error_msg       text,
    created_at      timestamptz not null default now()
);

create index if not exists idx_tool_log_turn on tool_call_log (turn_id);
create index if not exists idx_tool_log_user_time on tool_call_log (user_id, created_at desc);

-- =====================================================================
-- 3.5 PPT 生成模块：演示文稿主表（上线前手工执行一次，无 Flyway / 无启动期 DDL）
-- =====================================================================
create table if not exists ppt_deck (
    id              bigserial   primary key,
    user_id         bigint      not null references users (id),
    conversation_id bigint      not null references chat_conversation (id),
    artifact_id     bigint      references artifact (id),
    title           text        not null default '未命名演示文稿',
    theme_id        text        not null default 'editorial',
    status          text        not null default 'OUTLINE_DRAFT',
    stage           text        not null default 'OUTLINE',
    error_msg       text,
    outline_json    jsonb       not null default '{}',
    slides_json     jsonb       not null default '[]',
    source_summary  jsonb       not null default '[]',
    revision        int         not null default 1,
    created_at      timestamptz not null default now(),
    updated_at      timestamptz not null default now()
);

-- 幂等补齐（兼容早期建表环境）
alter table ppt_deck add column if not exists stage text not null default 'OUTLINE';
alter table ppt_deck add column if not exists error_msg text;

create unique index if not exists uk_ppt_deck_conversation on ppt_deck (conversation_id);
create index if not exists idx_ppt_deck_user on ppt_deck (user_id, updated_at desc);

-- =====================================================================
-- 3.6 channel_user_identity —— IM 渠道外部身份 ↔ users.id 映射表（1:N，支持飞书/QQ/预留 Telegram）
-- =====================================================================
alter table chat_conversation add column if not exists source_channel varchar(32) not null default 'web';
alter table chat_conversation add column if not exists source_scope varchar(16) not null default 'dm';
alter table chat_conversation add column if not exists agent_user_key varchar(128);

create table if not exists channel_user_identity (
    id                bigserial    primary key,
    user_id           bigint       not null references users (id),
    channel_type      varchar(32)  not null,                 -- feishu / qq_bot / telegram
    app_id            varchar(128) not null default '',
    identity_scope    varchar(32)  not null,                 -- unified / dm / group_member
    external_group_id varchar(128) not null default '',      -- 仅 group_member 时填群 ID
    external_user_id  varchar(128) not null,                 -- 飞书 open_id / QQ user_openid 或 member_openid
    union_id          varchar(128),
    external_nickname varchar(128),
    delete_flag       smallint     not null default 0,       -- 0=有效 1=已解绑
    last_active_at    timestamptz,
    created_at        timestamptz  not null default now(),
    updated_at        timestamptz  not null default now()
);

create unique index if not exists uk_channel_ext_uid
    on channel_user_identity (channel_type, app_id, identity_scope, external_group_id, external_user_id)
    where delete_flag = 0;

create unique index if not exists uk_channel_user_scope
    on channel_user_identity (user_id, channel_type, app_id, identity_scope, external_group_id)
    where delete_flag = 0;

create index if not exists idx_channel_identity_user
    on channel_user_identity (user_id)
    where delete_flag = 0;

-- =====================================================================
-- 3.7 channel_conversation_binding —— IM 聊天窗口 ↔ 当前活跃 Web 会话指针表
-- =====================================================================
create table if not exists channel_conversation_binding (
    id                     bigserial    primary key,
    channel_type           varchar(32)  not null,            -- feishu / qq_bot / telegram
    app_id                 varchar(128) not null default '',
    chat_scope             varchar(16)  not null,            -- dm / group
    external_chat_id       varchar(128) not null,            -- 私聊填 external_user_id，群聊填 external_group_id
    owner_user_id          bigint       not null references users (id),
    active_conversation_id bigint       references chat_conversation (id),
    trunk_conversation_id  bigint       references chat_conversation (id),
    created_at             timestamptz  not null default now(),
    updated_at             timestamptz  not null default now()
);

create unique index if not exists uk_channel_chat_binding
    on channel_conversation_binding (channel_type, app_id, chat_scope, external_chat_id);

alter table channel_conversation_binding
    add column if not exists trunk_conversation_id bigint references chat_conversation (id);

-- =====================================================================
-- 3.8 channel_task —— IM 窗口轻量任务账本（1 作品 = 1 任务卡 #seq = 1 独立分支会话）
-- =====================================================================
create table if not exists channel_task (
    id                   bigserial    primary key,
    channel_type         varchar(32)  not null,            -- feishu / qq_bot / telegram
    app_id               varchar(128) not null default '',
    chat_scope           varchar(16)  not null,            -- dm / group
    external_chat_id     varchar(128) not null,            -- 私聊填 external_user_id，群聊填 external_group_id
    task_seq             int          not null,            -- 窗口内从 1 递增短编号（#1, #2...）
    owner_user_id        bigint       not null references users (id),
    creator_external_uid varchar(128) not null default '',
    creator_label        varchar(64)  not null default '',
    mode                 varchar(32)  not null,            -- ppt / web_app
    conversation_id      bigint       not null references chat_conversation (id),
    title                varchar(200) not null default '未命名任务',
    status               varchar(32)  not null,            -- RUNNING / OUTLINE_DRAFT / PREVIEW / READY / PUBLISHED / FAILED
    latest_summary       text,
    public_url           text,
    last_trunk_msg_id    bigint,
    archived             boolean      not null default false,
    created_at           timestamptz  not null default now(),
    updated_at           timestamptz  not null default now()
);

create unique index if not exists uk_channel_task_window_seq
    on channel_task (channel_type, app_id, chat_scope, external_chat_id, task_seq);

create unique index if not exists uk_channel_task_conversation
    on channel_task (conversation_id);

create index if not exists idx_channel_task_window_active
    on channel_task (channel_type, app_id, chat_scope, external_chat_id, updated_at desc)
    where archived = false;

-- =====================================================================
-- 3.9 channel_task_event —— IM 窗口跨分支控制面只追加活动事件流（SuperAgent 分支→主干回流）
-- =====================================================================
create table if not exists channel_task_event (
    id               bigserial    primary key,
    channel_type     varchar(32)  not null,            -- feishu / qq_bot / telegram
    app_id           varchar(128) not null default '',
    chat_scope       varchar(16)  not null,            -- dm / group
    external_chat_id varchar(128) not null,            -- 私聊填 external_user_id，群聊填 external_group_id
    task_id          bigint       not null references channel_task (id) on delete cascade,
    task_seq         int          not null,            -- 冗余窗口短编号（#1, #2...），便于零 JOIN 渲染时间线
    mode             varchar(32)  not null default '', -- ppt / web_app
    event_type       varchar(32)  not null,            -- STARTED / CONTINUED / OUTLINE_READY / PREVIEW_READY / PPT_READY / PUBLISHED / STOPPED / FAILED
    actor_label      varchar(64)  not null default '', -- 触发人展示标签（群聊发言人或私聊用户）
    summary          text         not null,            -- 精炼单行事实摘要（用户修改指令或产物交付/降级结果）
    created_at       timestamptz  not null default now()
);

create index if not exists idx_channel_task_event_window_time
    on channel_task_event (channel_type, app_id, chat_scope, external_chat_id, created_at desc, id desc);

create index if not exists idx_channel_task_event_task_time
    on channel_task_event (task_id, created_at desc, id desc);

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

-- 说明：
-- · 站点静态文件不进 PG，落宿主机 /data/sites/{user_id}/{site_id}/v{n}/ 与 MinIO 归档；
-- · 沙箱源码工作区走 AgentScope 轻量快照（<1MB，排除 node_modules），不进业务表；
-- · MEMORY.md / memory/ 由 agentscope_store 承载，不在此重复建模；
-- · 每日用量聚合直接基于 chat_turn + idx_turn_user_time 在数据库端 GROUP BY，不建冗余汇总表。
--
-- =====================================================================
-- 4. 增量迁移脚本索引（均保持幂等，上线前按顺序手工执行）
--    · docs/2026-12-23-chat-turn-telemetry-migration.sql（chat_turn 死列清理 + 遥测重构 + 历史步数回填）
--    · docs/2026-12-23-provider-quota-migration.sql（自定义模型供应商 BYOK + 通用资源配额与流水表 + 存量回填）
-- =====================================================================
--
-- 历史 v0.7.0 迁移脚本：web_app 全链路重命名为 task（幂等，上线前人工执行）
-- begin;
--
-- update chat_conversation
--    set mode = 'task',
--        agent_id = 'task',
--        updated_at = now()
--  where mode = 'web_app' or agent_id = 'web-app';
--
-- update chat_turn
--    set mode = 'task'
--  where mode = 'web_app';
--
-- update channel_task
--    set mode = 'task',
--        updated_at = now()
--  where mode = 'web_app';
--
-- update channel_task_event
--    set mode = 'task'
--  where mode = 'web_app';
--
-- commit;
