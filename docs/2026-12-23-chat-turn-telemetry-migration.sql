-- =====================================================================
-- web-agent · chat_turn 上下文与用量可观测性重构迁移脚本（DDL + 回填 DML）
-- 日期：2026-12-23
-- 配套方案：docs/plans/2026-12-23-context-usage-observability-plan.md（V4）
-- 特性：完全幂等，可在 PostgreSQL 15+ 线上环境安全重复执行；
--       DROP COLUMN 为纯目录元数据变更（不重写表），新增列均带常量默认值（PG 11+ 毫秒级瞬时完成）。
-- =====================================================================

begin;

-- 1. 清理历史零读取死列（usage_detail / tool_call_count；保留 before_context_size 与 after_context_size 专供 edit-last / fork 精确切片）
alter table chat_turn drop column if exists usage_detail;
alter table chat_turn drop column if exists tool_call_count;

-- 2. 新增 4 个用于每日 SQL GROUP BY 聚合的标量列 + 回滚隔离标记 + 1 个强类型遥测 JSONB 列
alter table chat_turn add column if not exists cached_tokens         int     not null default 0;
alter table chat_turn add column if not exists cache_creation_tokens int     not null default 0;
alter table chat_turn add column if not exists reasoning_tokens      int     not null default 0;
alter table chat_turn add column if not exists step_count            int     not null default 0;
alter table chat_turn add column if not exists rewound               boolean not null default false;
alter table chat_turn add column if not exists telemetry             jsonb;

-- 3. 补齐用户维度按时间倒序复合索引（支撑 GET /api/users/usage/daily 按日聚合）
create index if not exists idx_turn_user_time
    on chat_turn (user_id, created_at desc);

-- 4. 历史存量数据平滑回填（DML）：
--    旧版本未记录 step_count，为已有真实 Token 消耗的终态历史轮次补记 step_count = 1，
--    保证上线后历史会话与每日用量统计的步数口径连贯一致。
update chat_turn
   set step_count = 1
 where step_count = 0
   and status in ('DONE', 'STOPPED', 'ERROR')
   and (prompt_tokens > 0 or completion_tokens > 0);

commit;
