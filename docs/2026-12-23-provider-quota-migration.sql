-- =====================================================================
-- web-agent · 自定义模型供应商（BYOK）+ 通用资源配额引擎 迁移脚本（PG 15+）
-- 上线前请按顺序手工执行（完全幂等，可重复执行）
-- =====================================================================

begin;

-- 1. users 表新增用户默认模型偏好
--    null 或 'platform' 表示使用平台默认模型；'provider:{id}:{modelId}' 表示自定义模型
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
    models             jsonb        not null default '[]',   -- [{id, label, supportsThinking}]（上下文窗口统一默认 1M）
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
