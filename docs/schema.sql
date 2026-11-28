-- =====================================================================
-- web-agent · PostgreSQL schema (PG 15+)
-- 设计文档：docs/agent-architecture.md（v3.2 · 最终冻结版）
--
-- 重要：AgentScope 的内部持久化表由官方扩展自动创建，**不要手写**：
--   · agentscope_store        ← PostgresBaseStore / JdbcBaseStore（workspace / MEMORY.md / sessions）
--   · agentscope_*_state      ← PostgresAgentStateStore / JdbcAgentStateStore（对话上下文/状态）
--   建表方式交由官方扩展管理；后续纳入 Flyway 时关闭自动建表，改用官方 DDL 快照。
-- 本文件只放 **MVP 业务表**；M4 扩展表置于文件末尾注释保留。
-- =====================================================================

create extension if not exists pg_trgm;

-- =====================================================================
-- 0. 用户账号（MVP 独立极简登录，统一 JWT + HttpOnly Cookie）
-- =====================================================================

create table if not exists sys_user (
    id            bigserial   primary key,
    username      text        not null,
    password_hash text        not null,
    avatar_url    text,                                      -- 头像完整访问 URL（MinIO），未上传为 null
    status        smallint    not null default 1,       -- 1=正常 0=禁用
    created_at    timestamptz not null default now(),
    updated_at    timestamptz not null default now()
);

create unique index if not exists uk_sys_user_username on sys_user (username);

-- =====================================================================
-- 1. 会话、轮次与消息（模式绑定会话，支持一键派生新模式会话）
-- =====================================================================

create table if not exists chat_conversation (
    id                     bigserial   primary key,
    user_id                bigint      not null references sys_user (id),
    -- agent_id 对应 AgentScope 状态域（如 chat / web-app / ppt-maker / deep-researcher）
    agent_id               text        not null default 'chat',
    -- mode 表示前端交互模式：chat / web_app（MVP）| ppt / deep_research（后期）
    mode                   text        not null default 'chat',
    -- 从已有对话分叉派生会话时，记录源会话 ID 与分叉锚点消息 ID
    parent_conversation_id bigint      references chat_conversation (id),
    fork_from_message_id   bigint,
    title                  text        not null default '新对话',
    session_id             text        not null,        -- = "chat-" + id，对应 RuntimeContext.sessionId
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
-- 1.1 chat_turn —— 一轮生成（并发闸门 + 多模型用量 + 断线续传水位）
--     热事件流在 DurableRuntime 或 Redis Stream (turn:{id}:events, TTL 1h)
-- ---------------------------------------------------------------------
create table if not exists chat_turn (
    id                bigserial   primary key,
    conversation_id   bigint      not null references chat_conversation (id),
    user_id           bigint      not null references sys_user (id),
    mode              text        not null default 'chat',    -- 与所属会话模式一致，便于按模式统计
    -- 状态预留 WAITING_INPUT，供后期 PPT 大纲确认 / DeepResearch Plan Mode HITL 使用
    status            text        not null default 'RUNNING', -- RUNNING / WAITING_INPUT / DONE / STOPPED / ERROR
    last_seq          int         not null default 0,         -- 已产出的最后一个事件序号（续传用）
    model_id          text,                                   -- 主推理模型 ID
    prompt_tokens     int         not null default 0,         -- 本轮汇总输入 token
    completion_tokens int         not null default 0,         -- 本轮汇总输出 token
    usage_detail      jsonb       not null default '{}',      -- 分模型槽位用量 {"chat":{...},"builder":{...}}
    tool_call_count     int         not null default 0,
    elapsed_ms          bigint,
    error_code          text,
    before_context_size int,                                  -- 本轮执行前 AgentState.context.size() 水位
    after_context_size  int,                                  -- 本轮执行后 AgentState.context.size() 水位
    created_at          timestamptz not null default now(),
    finished_at         timestamptz
);

-- 同一会话只允许一个活跃轮次（RUNNING 或等待人工确认 WAITING_INPUT）
create unique index if not exists uk_turn_active
    on chat_turn (conversation_id)
    where status in ('RUNNING', 'WAITING_INPUT');

create index if not exists idx_turn_conv on chat_turn (conversation_id, id desc);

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
    user_id         bigint      not null references sys_user (id),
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
    user_id         bigint      references sys_user (id),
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
    user_id         bigint      not null references sys_user (id),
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
    user_id         bigint      references sys_user (id),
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
    user_id         bigint      not null references sys_user (id),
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
-- 4. M4 扩展表（MVP 暂不启用，保留设计供后续按需放开）
-- =====================================================================
--
-- -- 4.1 agent_tool_grant —— 动态工具白名单（M4 启用时按 AgentScope 实际注册工具名对齐）
-- create table if not exists agent_tool_grant (
--     id         bigserial primary key,
--     agent_id   text      not null,
--     tool_name  text      not null,
--     mode       text      not null default 'ALLOW',      -- ALLOW / DENY
--     config     jsonb,
--     enabled    boolean   not null default true,
--     created_at timestamptz not null default now(),
--     unique (agent_id, tool_name)
-- );
--
-- -- 4.2 usage_daily —— 成本看板定时聚合（M4 启用，聚合自 chat_turn.usage_detail）
-- create table if not exists usage_daily (
--     day               date   not null,
--     user_id           bigint not null,
--     agent_id          text   not null,
--     model_id          text   not null,
--     prompt_tokens     bigint not null default 0,
--     completion_tokens bigint not null default 0,
--     turn_count        int    not null default 0,
--     tool_call_count   int    not null default 0,
--     build_count       int    not null default 0,
--     primary key (day, user_id, agent_id, model_id)
-- );

-- 说明：
-- · 站点静态文件不进 PG，落宿主机 /data/sites/{user_id}/{site_id}/v{n}/ 与 MinIO 归档；
-- · 沙箱源码工作区走 AgentScope 轻量快照（<1MB，排除 node_modules），不进业务表；
-- · MEMORY.md / memory/ 由 agentscope_store 承载，不在此重复建模。
--
-- =====================================================================
-- 5. 已有环境幂等增量迁移 SQL（启动时 TurnPersistenceManager 亦会自动幂等执行）
-- =====================================================================
-- ALTER TABLE chat_conversation ADD COLUMN IF NOT EXISTS fork_from_message_id bigint;
-- ALTER TABLE chat_message ADD COLUMN IF NOT EXISTS inherited boolean NOT NULL DEFAULT false;
-- ALTER TABLE chat_turn ADD COLUMN IF NOT EXISTS before_context_size int;
-- ALTER TABLE chat_turn ADD COLUMN IF NOT EXISTS after_context_size int;
-- -- 可选：确认旧数据不再依赖 seed_context 后手动回收列
-- -- ALTER TABLE chat_conversation DROP COLUMN IF EXISTS seed_context;
