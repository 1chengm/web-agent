# IM 多渠道 SuperAgent Router 与主干-分支连续上下文（v0.6.0）开发计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 借鉴 DeepSeek SuperAgent（DSH）与协同空间 Flock 的「Sessionless 连续时间线 + Fast/Slow 双层轻量 Router + 模型提议/程序裁决 + Inline/Spill 双向同步」范式，彻底解决飞书/QQ 聊天窗内「起新 PPT/Web 会话导致上下游失忆、不同作品互相串版、后台构建阻塞普通闲聊」三大体验痛点，同时 100% 保持 Web 工作台「一会话一应用 / 一会话一 PPT」画布与 RBAC/群聊安全隔离零破坏。

**Architecture:** 每个 IM 聊天窗口（私聊或群聊）永久绑定 1 条常驻 `CHAT` 主干会话（`trunk_conversation_id`，仅 `/new` 时重置）与一张轻量任务账本（`channel_task`，严格守住「1 独立作品 = 1 任务卡 `#seq` = 1 独立分支 `chat_conversation`」铁律）。入站消息先走 0ms Fast Path 规则门禁（显式斜杠指令、未绑定群友硬拦进主干 Chat、唯一 `OUTLINE_DRAFT` 粘性确认），仅对已绑定用户的模糊自然语言触发 ~300ms 极薄 Slow Path `ChannelIntentRouter`（无工具、关闭 thinking、`temperature=0.0`），输出结构化路由提议并由 Java 核心硬裁决；新建分支时自动 Inline 注入主干近期原始对话（防传话失真），续接分支时仅附带上次执行后的主干增量消息（`<recent_trunk_delta>`），分支完成大纲/导出/构建/发布里程碑时自动将精简摘要回流写入主干 `chat_message` 与 `AgentState`（并驱逐 JVM 状态缓存）。

**Tech Stack:** Java 21 · Spring Boot 4.1.1 · AgentScope Java 2.0.5 (`ModelFactory` / `GenerateOptions` / `AgentStateStore` / `HarnessAgentExecutor`) · MyBatis-Plus 3.5.17 · PostgreSQL 15+ · Redis (`StringRedisTemplate`) · Jackson 2 (`@Qualifier("jackson2ObjectMapper")`) · JUnit 5 + Mockito。

---

## 0. 全局设计冻结与核心不变量

### 0.1 架构与消息流转全景

```mermaid
flowchart TD
    Msg["IM 入站消息（QQ / 飞书）"] --> ClarifyCheck{"存在 120s 内待确认 CLARIFY？"}
    ClarifyCheck -->|"命中（用户回复 #1 / 1 / 标题）"| CoreGate
    ClarifyCheck -->|"否"| FastPath["① Fast Path 确定性门禁（0ms）<br/>/bind · /help · /new · /tasks · /ppt · /web · /web publish<br/>未绑定群友硬路由进主干 Chat"]

    FastPath -->|"未绑定群友"| TrunkChat
    FastPath -->|"显式斜杠指令 / 唯一待确认大纲粘性词"| CoreGate
    FastPath -->|"已绑定用户自然语言"| SlowRouter["② Slow Path 轻量 Router 模型（~300ms）<br/>输入：主干近 8 条原文 + 近 5 张任务卡 + 当前消息<br/>输出 JSON：DIRECT_CHAT / START_PPT / START_WEB_APP / CONTINUE_TASK / PUBLISH_WEB_APP / CLARIFY"]

    SlowRouter --> CoreGate["③ 程序确定性裁决（Model Proposes, Code Decides）<br/>校验绑定/停用态 + 群频控 + 校验 taskSeq 真实存在"]

    CoreGate -->|"CLARIFY（多任务歧义）"| ClarifyReply["回复候选任务清单并暂存 Redis 120s"]
    CoreGate -->|"DIRECT_CHAT"| TrunkChat["常驻主干会话 trunk (CHAT)<br/>永不被 PPT/Web 覆盖，后台构建期间照常并发对话"]
    CoreGate -->|"START_PPT / CONTINUE PPT"| WorkerPPT["独立 PPT 分支会话 (PPT · task#N)<br/>新建：Inline 注入主干近 10 条原文<br/>续接：附带主干增量 <recent_trunk_delta>"]
    CoreGate -->|"START_WEB_APP / CONTINUE WEB"| WorkerWeb["独立 Web 分支会话 (WEB_APP · task#N)<br/>新建：全新 siteId 从 v1 起步<br/>续接：同 siteId 迭代 v2（v1 可回滚）"]
    CoreGate -->|"PUBLISH_WEB_APP"| SyncPub["0ms 同步调 PublishService.publish<br/>返回免登公开链接 /sites/{uid}/{siteId}/"]

    WorkerPPT -. "里程碑回流：更新 channel_task + 写入主干摘要 + 驱逐 Chat 缓存" .-> TrunkChat
    WorkerWeb -. "里程碑回流：更新 channel_task + 写入主干摘要 + 驱逐 Chat 缓存" .-> TrunkChat
    SyncPub -. "发布链接回流主干与任务卡" .-> TrunkChat
```

### 0.2 后台「新建 vs 复用会话」精确判定矩阵

| 场景 | 是否新建 `chat_conversation`？ | 目标会话 | 上下文策略 |
| :--- | :---: | :--- | :--- |
| 窗口首次对话，或 `/new` 重置 | ✅ 新建 `CHAT` 主干 | `trunk_conversation_id` | 成为常驻主干；`/new` 时将旧 `channel_task` 全部标记 `archived=true` |
| `START_PPT`（`/ppt <主题>` 或 Router 判全新 PPT 主题） | ✅ 新建 `PPT` 分支 + 新 `channel_task` (`#seq`) | 新 `branch_conv_id` | 从主干 Inline 注入最近 10 条原文（≤3000 字），绝不覆盖旧 PPT |
| `START_WEB_APP`（`/web <需求>` 或 Router 判全新应用） | ✅ 新建 `WEB_APP` 分支 + 新 `channel_task` (`#seq`) | 新 `branch_conv_id` | 分配全新 `siteId` 从 `v1` 起步，从主干 Inline 注入最近 10 条原文 |
| `DIRECT_CHAT`（日常对话 / 追问前文 / 未绑定群友） | ❌ 复用主干 | `trunk_conversation_id` | 连续读取主干历史 + 各分支回流摘要，与运行中 Worker **并发互不阻塞** |
| `CONTINUE_TASK(#seq)`（确认大纲 / 改页 / 换主题 / 迭代 `v2`） | ❌ 复用指定任务分支 | `channel_task.conversation_id` | 分支自有完整历史 + 主干增量 `<recent_trunk_delta>`（`id > last_trunk_msg_id`，≤4 条 / 1200 字） |
| `PUBLISH_WEB_APP(#seq)`（`/web publish [#seq]` 或自然语言发布） | ❌ 不建会话 | 0ms 同步调 `PublishService` | 更新任务卡为 `PUBLISHED` + `public_url`，回流发布链接至主干 |
| `CLARIFY`（多任务指代模糊） | ❌ 不建会话 | 暂存 Redis 120s 并反问 | 用户下一句回复 `#1` / `1` / 关键词后直接无缝执行原请求 |

### 0.3 严格遵守的工程规约（阿里巴巴 Java 开发手册嵩山版）

- **全量构造器注入**：所有 Spring Bean 使用 `@RequiredArgsConstructor` + `private final`（0 处 `@Autowired`），多 Bean 字段加 `@Qualifier`（已由 `lombok.config` + `Dockerfile` 保障拷贝到构造器参数）。
- **严格单向分层**：`controller/gateway -> service -> manager -> mapper`；`channel/router` 仅依赖 `agent/model`、`config`、`common`、`model`，严禁依赖 `service.*` 或 `mapper.*`。
- **Jackson 2 规范**：后端 JSON 序列化/反序列化统一使用 `com.fasterxml.jackson.databind.ObjectMapper` 并标注 `@Qualifier("jackson2ObjectMapper")`，严禁混用 `tools.jackson.*`。
- **超过 2 个业务参数一律封装 `*Param`**：入参对象统一放入 `com.mcc.webagent.model.param`。
- **零启动 DDL**：所有增量 SQL 幂等追加至 `docs/schema.sql`，严禁 Flyway 或启动自动建表。

### 0.4 文件结构与职责总览

**新建文件：**
- `src/main/java/com/mcc/webagent/common/enums/ChannelTaskStatusEnum.java` — 任务卡生命周期状态枚举（`RUNNING` / `OUTLINE_DRAFT` / `PREVIEW` / `READY` / `PUBLISHED` / `FAILED`）
- `src/main/java/com/mcc/webagent/common/enums/ChannelIntentActionEnum.java` — Slow Path Router 意图动作枚举（`DIRECT_CHAT` / `START_PPT` / `START_WEB_APP` / `CONTINUE_TASK` / `PUBLISH_WEB_APP` / `CLARIFY`）
- `src/main/java/com/mcc/webagent/model/po/ChannelTaskPO.java` — `channel_task` 任务账本实体
- `src/main/java/com/mcc/webagent/mapper/ChannelTaskMapper.java` — `channel_task` MyBatis-Plus Mapper
- `src/main/java/com/mcc/webagent/model/param/ChannelTaskCreateParam.java` — 创建任务卡入参
- `src/main/java/com/mcc/webagent/model/param/ChannelTaskWindowParam.java` — 聊天窗口四元组查询入参
- `src/main/java/com/mcc/webagent/model/param/ChannelTaskUpdateParam.java` — 更新任务卡状态/摘要/链接/主干水位入参
- `src/main/java/com/mcc/webagent/manager/ChannelTaskManager.java` — `channel_task` 原子 CRUD 与窗口内自增 `task_seq` 管理
- `src/main/java/com/mcc/webagent/channel/util/ChannelContextFormatter.java` — 主干近期原文 `<channel_recent_context>`、增量 `<recent_trunk_delta>` 与任务卡清单格式化纯工具类
- `src/main/java/com/mcc/webagent/channel/router/ChannelIntentDecision.java` — Slow Path Router 不可变决策记录
- `src/main/java/com/mcc/webagent/model/param/ChannelIntentRouteParam.java` — Slow Path Router 路由输入参数
- `src/main/java/com/mcc/webagent/channel/router/ChannelIntentRouter.java` — 极薄非思考 JSON 分类路由客户端（含超时与降级安全壳）

**修改文件：**
- `docs/schema.sql` — `channel_conversation_binding` 增量加 `trunk_conversation_id` + 新增 `channel_task` 建表与索引
- `src/main/java/com/mcc/webagent/config/WebAgentProperties.java` — `Channel` 新增 `Router` 嵌套配置项
- `src/main/resources/application.yaml` & `src/test/resources/application-test.yaml` & `deploy/.env.example` — 新增 `webagent.channel.router.*` 环境变量配置（测试 profile 默认关闭 LLM Router）
- `src/main/java/com/mcc/webagent/common/enums/ChannelCommandActionEnum.java` — 新增 `LIST_TASKS`
- `src/main/java/com/mcc/webagent/common/constant/RedisKeyConstant.java` — 新增 `CHANNEL_CLARIFY_PREFIX` 与 `CHANNEL_TRUNK_PENDING_NOTES_PREFIX`
- `src/main/java/com/mcc/webagent/model/po/ChannelConversationBindingPO.java` & `src/main/java/com/mcc/webagent/model/param/ChannelChatBindingParam.java` & `src/main/java/com/mcc/webagent/manager/ChannelBindingManager.java` — 增加 `trunkConversationId` 字段及读写/自愈清理方法
- `src/main/java/com/mcc/webagent/manager/TurnPersistenceManager.java` — 增加 `listRecentMessages`、`listMessagesAfterId`、`findLatestMessageId`、`insertMilestoneNoteMessage`
- `src/main/java/com/mcc/webagent/manager/AgentStateManager.java` — 增加 `appendSummaryNote`（严格维持 USER+ASSISTANT 交替角色防 LLM 400）
- `src/main/java/com/mcc/webagent/channel/router/ChannelCommandRouter.java` — 支持 `/tasks`、`#seq` 解析与新主题守卫
- `src/main/java/com/mcc/webagent/service/impl/ChannelIngressServiceImpl.java` — 升级为主干+分支双轨、Fast/Slow 双层路由、Inline/Delta 注入、Milestone 双向回流 + JVM 缓存驱逐、120s `CLARIFY` 续接
- `src/test/java/com/mcc/webagent/WebAgentApplicationTests.java` — 增加 `@MockitoBean private ChannelTaskMapper channelTaskMapper;`
- `docs/agent-architecture.md` & `docs/README.md` — 更新 v0.6.0 架构说明

**测试文件（新建/更新）：**
- `src/test/java/com/mcc/webagent/manager/ChannelTaskManagerTest.java` (新建)
- `src/test/java/com/mcc/webagent/channel/util/ChannelContextFormatterTest.java` (新建)
- `src/test/java/com/mcc/webagent/channel/router/ChannelIntentRouterTest.java` (新建)
- `src/test/java/com/mcc/webagent/common/enums/ChannelEnumsAndConfigTest.java` (更新)
- `src/test/java/com/mcc/webagent/manager/AgentStateManagerTest.java` (更新)
- `src/test/java/com/mcc/webagent/channel/router/ChannelCommandRouterTest.java` (更新)
- `src/test/java/com/mcc/webagent/service/impl/ChannelIngressServiceImplTest.java` (更新)

---

## Task 1: Schema DDL、配置项、枚举与 Redis 键常量

**Files:**
- Modify: `docs/schema.sql:450-470`
- Create: `src/main/java/com/mcc/webagent/common/enums/ChannelTaskStatusEnum.java`
- Create: `src/main/java/com/mcc/webagent/common/enums/ChannelIntentActionEnum.java`
- Modify: `src/main/java/com/mcc/webagent/common/enums/ChannelCommandActionEnum.java`
- Modify: `src/main/java/com/mcc/webagent/common/constant/RedisKeyConstant.java`
- Modify: `src/main/java/com/mcc/webagent/config/WebAgentProperties.java:287-335`
- Modify: `src/main/resources/application.yaml:150-175`
- Modify: `src/test/resources/application-test.yaml`
- Modify: `deploy/.env.example:115-145`
- Test: `src/test/java/com/mcc/webagent/common/enums/ChannelEnumsAndConfigTest.java`

- [ ] **Step 1: 扩展单元测试覆盖新增枚举、Redis 键与 Router 配置默认值**

编辑 `src/test/java/com/mcc/webagent/common/enums/ChannelEnumsAndConfigTest.java`，在 `shouldParseChannelTypesAndBuildRedisKeys()` 中更新与新增断言：

```java
assertEquals(9, ChannelCommandActionEnum.values().length);
assertEquals(ChannelTaskStatusEnum.OUTLINE_DRAFT, ChannelTaskStatusEnum.fromCode("OUTLINE_DRAFT").orElseThrow());
assertEquals(ChannelTaskStatusEnum.PUBLISHED, ChannelTaskStatusEnum.fromCode("published").orElseThrow());
assertEquals(ChannelIntentActionEnum.CONTINUE_TASK, ChannelIntentActionEnum.fromCode("continue_task").orElseThrow());
assertEquals(ChannelIntentActionEnum.CLARIFY, ChannelIntentActionEnum.fromCode("CLARIFY").orElseThrow());

assertEquals("channel:clarify:qq_bot:app1:group:g1:u1",
        RedisKeyConstant.buildChannelClarifyKey("qq_bot", "app1", "group", "g1", "u1"));
assertEquals("channel:trunk:pending:99",
        RedisKeyConstant.buildChannelTrunkPendingNotesKey(99L));

assertTrue(props.getChannel().getRouter().isEnabled());
assertEquals("router", props.getChannel().getRouter().getModelSlot());
assertEquals(5, props.getChannel().getRouter().getTimeoutSeconds());
assertEquals(10, props.getChannel().getRouter().getTrunkInlineMessages());
assertEquals(3000, props.getChannel().getRouter().getTrunkInlineMaxChars());
assertEquals(4, props.getChannel().getRouter().getDeltaMaxMessages());
assertEquals(1200, props.getChannel().getRouter().getDeltaMaxChars());
assertEquals(5, props.getChannel().getRouter().getMaxRecentTasks());
assertEquals(120, props.getChannel().getRouter().getClarifyTtlSeconds());
```

- [ ] **Step 2: 运行单测确认编译/断言失败（TDD 红灯）**

Run: `.\mvnw.cmd test -Dtest=ChannelEnumsAndConfigTest`
Expected: FAIL（`ChannelTaskStatusEnum`、`ChannelIntentActionEnum`、新 Redis 键与 `router` 配置尚未定义）。

- [ ] **Step 3: 编写幂等 DDL 与所有新增枚举、Redis 键与配置属性**

1. 在 `docs/schema.sql` 的 `3.7` 节末尾追加 `trunk_conversation_id` 增量列与 `3.8 channel_task` 表：

```sql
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
```

2. 新建 `src/main/java/com/mcc/webagent/common/enums/ChannelTaskStatusEnum.java`：

```java
package com.mcc.webagent.common.enums;

import java.util.Locale;
import java.util.Optional;

/**
 * IM 渠道轻量任务账本（{@code channel_task}）生命周期状态枚举。
 *
 * @author web-agent
 * @since 2026-12-05
 */
public enum ChannelTaskStatusEnum {

    RUNNING("RUNNING", "处理中"),
    OUTLINE_DRAFT("OUTLINE_DRAFT", "大纲待确认"),
    PREVIEW("PREVIEW", "预览版已就绪"),
    READY("READY", "已完成"),
    PUBLISHED("PUBLISHED", "已发布"),
    FAILED("FAILED", "执行失败");

    private final String code;
    private final String displayLabel;

    ChannelTaskStatusEnum(String code, String displayLabel) {
        this.code = code;
        this.displayLabel = displayLabel;
    }

    public String getCode() {
        return code;
    }

    public String getDisplayLabel() {
        return displayLabel;
    }

    public boolean matches(String raw) {
        return raw != null && code.equalsIgnoreCase(raw.trim());
    }

    public static Optional<ChannelTaskStatusEnum> fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (ChannelTaskStatusEnum item : values()) {
            if (item.code.equals(normalized)) {
                return Optional.of(item);
            }
        }
        return Optional.empty();
    }
}
```

3. 新建 `src/main/java/com/mcc/webagent/common/enums/ChannelIntentActionEnum.java`：

```java
package com.mcc.webagent.common.enums;

import java.util.Locale;
import java.util.Optional;

/**
 * Slow Path 轻量 Router 模型输出的意图动作枚举（模型仅提议，由程序确定性核心裁决）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
public enum ChannelIntentActionEnum {

    DIRECT_CHAT("DIRECT_CHAT"),
    START_PPT("START_PPT"),
    START_WEB_APP("START_WEB_APP"),
    CONTINUE_TASK("CONTINUE_TASK"),
    PUBLISH_WEB_APP("PUBLISH_WEB_APP"),
    CLARIFY("CLARIFY");

    private final String code;

    ChannelIntentActionEnum(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public static Optional<ChannelIntentActionEnum> fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (ChannelIntentActionEnum item : values()) {
            if (item.code.equals(normalized)) {
                return Optional.of(item);
            }
        }
        return Optional.empty();
    }
}
```

4. 在 `ChannelCommandActionEnum.java` 新增枚举项 `LIST_TASKS`（用于 `/tasks` 与 `任务列表` 指令）。
5. 在 `RedisKeyConstant.java` 新增常量与构造器：
   - `CHANNEL_CLARIFY_PREFIX = "channel:clarify:"` + `buildChannelClarifyKey(channelType, appId, chatScope, externalChatId, externalUserId)`
   - `CHANNEL_TRUNK_PENDING_NOTES_PREFIX = "channel:trunk:pending:"` + `buildChannelTrunkPendingNotesKey(Long trunkConversationId)`
6. 在 `WebAgentProperties.Channel` 新增 `private Router router = new Router();` 嵌套类：

```java
@Data
public static class Router {
    private boolean enabled = true;
    private String modelSlot = "router";
    private int timeoutSeconds = 5;
    private int trunkInlineMessages = 10;
    private int trunkInlineMaxChars = 3000;
    private int deltaMaxMessages = 4;
    private int deltaMaxChars = 1200;
    private int maxRecentTasks = 5;
    private int clarifyTtlSeconds = 120;
    private int outlineStickyMinutes = 15;
}
```

7. 在 `application.yaml` 与 `deploy/.env.example` 补齐 `webagent.channel.router.*` 环境变量映射；在 `src/test/resources/application-test.yaml` 中设置 `webagent.channel.router.enabled: false`。

- [ ] **Step 4: 运行单测确认全部通过**

Run: `.\mvnw.cmd test -Dtest=ChannelEnumsAndConfigTest`
Expected: PASS（0 failures）。

- [ ] **Step 5: 提交 Task 1**

```bash
git add docs/schema.sql deploy/.env.example src/main/resources/application.yaml src/test/resources/application-test.yaml \
  src/main/java/com/mcc/webagent/common/enums/ src/main/java/com/mcc/webagent/common/constant/RedisKeyConstant.java \
  src/main/java/com/mcc/webagent/config/WebAgentProperties.java src/test/java/com/mcc/webagent/common/enums/ChannelEnumsAndConfigTest.java
git commit -m "feat(channel): add channel_task schema, trunk pointer column, router config and enums"
```

---

## Task 2: `channel_task` 持久化层、窗口任务账本 Manager 与 `trunk_conversation_id` 升级

**Files:**
- Create: `src/main/java/com/mcc/webagent/model/po/ChannelTaskPO.java`
- Create: `src/main/java/com/mcc/webagent/mapper/ChannelTaskMapper.java`
- Create: `src/main/java/com/mcc/webagent/model/param/ChannelTaskWindowParam.java`
- Create: `src/main/java/com/mcc/webagent/model/param/ChannelTaskCreateParam.java`
- Create: `src/main/java/com/mcc/webagent/model/param/ChannelTaskUpdateParam.java`
- Create: `src/main/java/com/mcc/webagent/manager/ChannelTaskManager.java`
- Modify: `src/main/java/com/mcc/webagent/model/po/ChannelConversationBindingPO.java`
- Modify: `src/main/java/com/mcc/webagent/model/param/ChannelChatBindingParam.java`
- Modify: `src/main/java/com/mcc/webagent/manager/ChannelBindingManager.java`
- Test: `src/test/java/com/mcc/webagent/manager/ChannelTaskManagerTest.java` (新建)

- [ ] **Step 1: 编写 `ChannelTaskManagerTest` 失败单测**

新建 `src/test/java/com/mcc/webagent/manager/ChannelTaskManagerTest.java`，覆盖：
1. 窗口内首次建任务分配 `taskSeq = 1`，第二次分配 `taskSeq = 2`（查 `max(task_seq) + 1`，并发 `DuplicateKeyException` 自动重试最多 3 次）；
2. `listRecentActiveTasks(window, limit)` 仅查 `archived = false` 并按 `updatedAt DESC` 排序；
3. `findByWindowAndSeq(window, seq)` 与 `findByConversationId(convId)` 精准查询；
4. `updateTaskProgress(param)` 仅更新非空字段并刷新 `updatedAt`；
5. `archiveWindowTasks(window)` 批量置 `archived = true`。

```java
package com.mcc.webagent.manager;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelTaskStatusEnum;
import com.mcc.webagent.mapper.ChannelTaskMapper;
import com.mcc.webagent.model.param.ChannelTaskCreateParam;
import com.mcc.webagent.model.param.ChannelTaskUpdateParam;
import com.mcc.webagent.model.param.ChannelTaskWindowParam;
import com.mcc.webagent.model.po.ChannelTaskPO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ChannelTaskManagerTest {

    private ChannelTaskMapper taskMapper;
    private ChannelTaskManager manager;

    @BeforeEach
    void setUp() {
        taskMapper = mock(ChannelTaskMapper.class);
        manager = new ChannelTaskManager(taskMapper);
    }

    @Test
    void insertTaskShouldAllocateNextSeqAndRetryOnDuplicateKey() {
        ChannelTaskPO prev = new ChannelTaskPO();
        prev.setTaskSeq(2);
        when(taskMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(prev));
        when(taskMapper.insert(any(ChannelTaskPO.class)))
                .thenThrow(new DuplicateKeyException("seq conflict"))
                .thenReturn(1);

        ChannelTaskPO created = manager.insertTask(ChannelTaskCreateParam.builder()
                .channelType("qq_bot")
                .appId("app1")
                .chatScope("group")
                .externalChatId("grp9")
                .ownerUserId(900L)
                .creatorExternalUid("m_alice")
                .creatorLabel("产品Alice")
                .mode(AgentModeEnum.PPT.getCode())
                .conversationId(501L)
                .title("四六级考试详情指导")
                .status(ChannelTaskStatusEnum.RUNNING.getCode())
                .lastTrunkMsgId(88L)
                .build());

        assertEquals(3, created.getTaskSeq());
        assertEquals(Boolean.FALSE, created.getArchived());
        assertEquals(88L, created.getLastTrunkMsgId());
        verify(taskMapper, times(2)).insert(any(ChannelTaskPO.class));
    }

    @Test
    void updateTaskProgressAndArchiveShouldInvokeMapperUpdate() {
        manager.updateTaskProgress(ChannelTaskUpdateParam.builder()
                .taskId(10L)
                .status(ChannelTaskStatusEnum.PUBLISHED.getCode())
                .title("咖啡活动报名页")
                .latestSummary("v1 已发布")
                .publicUrl("https://www.epsilon.beauty/sites/900/15/")
                .lastTrunkMsgId(95L)
                .build());
        verify(taskMapper, times(1)).update(isNull(), any());

        manager.archiveWindowTasks(ChannelTaskWindowParam.of("qq_bot", "app1", "group", "grp9"));
        verify(taskMapper, times(2)).update(isNull(), any());
    }
}
```

- [ ] **Step 2: 运行单测确认失败（TDD 红灯）**

Run: `.\mvnw.cmd test -Dtest=ChannelTaskManagerTest`
Expected: FAIL（`ChannelTaskManager` / `ChannelTaskPO` 等未定义）。

- [ ] **Step 3: 实现 `ChannelTaskPO`、`ChannelTaskMapper`、3 个 `*Param`、`ChannelTaskManager` 及 `ChannelBindingManager` 主干指针升级**

1. `ChannelTaskPO.java`：映射 `channel_task` 全部列，`createdAt` 标 `@TableField(fill = FieldFill.INSERT)`，`updatedAt` 标 `@TableField(fill = FieldFill.INSERT_UPDATE)`。
2. `ChannelTaskMapper.java`：`@Mapper public interface ChannelTaskMapper extends BaseMapper<ChannelTaskPO> {}`。
3. `ChannelTaskWindowParam.java`、`ChannelTaskCreateParam.java`、`ChannelTaskUpdateParam.java`：使用 `@Data @Builder @NoArgsConstructor @AllArgsConstructor`，其中 `ChannelTaskWindowParam` 提供 `static of(channelType, appId, chatScope, externalChatId)` 便捷工厂。
4. `ChannelTaskManager.java`（`@Component @RequiredArgsConstructor`）：
   - `insertTask(ChannelTaskCreateParam param)`：按窗口四元组查 `ORDER BY task_seq DESC LIMIT 1` 计算 `nextSeq = max + 1`，插入遇到 `DuplicateKeyException` 时重新查询并递增重试（最多 3 次）。
   - `listRecentActiveTasks(ChannelTaskWindowParam window, int limit)`：查 `archived = false` 按 `updatedAt DESC, id DESC LIMIT limit`。
   - `findByWindowAndSeq(ChannelTaskWindowParam window, int taskSeq)`：按窗口 + `taskSeq` + `archived = false` 精准查询。
   - `findByConversationId(Long conversationId)`：按 `conversation_id` 查询。
   - `updateTaskProgress(ChannelTaskUpdateParam param)`：只对非空字段调用 `LambdaUpdateWrapper.set(...)`，统一刷新 `updatedAt`。
   - `archiveWindowTasks(ChannelTaskWindowParam window)`：将窗口下全部 `archived = false` 任务批量置 `archived = true`（用于 `/new` 重置及 DM 解绑/换绑）。
5. 升级 `ChannelConversationBindingPO.java`、`ChannelChatBindingParam.java`、`ChannelBindingManager.java`：
   - 新增字段 `private Long trunkConversationId;`；
   - `ChannelBindingManager` 新增 `upsertTrunkBinding(ChannelChatBindingParam param)`（同步写 `trunkConversationId` 与 `activeConversationId` 兼容旧字段）和 `clearTrunkConversation(Long bindingId)`（同时清空 `trunkConversationId` 与 `activeConversationId`）。
   - 注意：`ChannelBindServiceImpl` 解绑/换绑删除 DM 绑定行时，同步调用 `channelTaskManager.archiveWindowTasks(ChannelTaskWindowParam.of(channel, appId, "dm", extUserId))`，防止换绑后新账号误命中旧账号的任务卡！

- [ ] **Step 4: 运行测试验证通过**

Run: `.\mvnw.cmd test -Dtest=ChannelTaskManagerTest,ChannelBindingManagerTest,ChannelBindServiceImplTest`
Expected: PASS（0 failures）。

- [ ] **Step 5: 提交 Task 2**

```bash
git add src/main/java/com/mcc/webagent/model/po/ src/main/java/com/mcc/webagent/model/param/ \
  src/main/java/com/mcc/webagent/mapper/ChannelTaskMapper.java src/main/java/com/mcc/webagent/manager/ \
  src/main/java/com/mcc/webagent/service/impl/ChannelBindServiceImpl.java \
  src/test/java/com/mcc/webagent/manager/ChannelTaskManagerTest.java src/test/java/com/mcc/webagent/service/impl/ChannelBindServiceImplTest.java
git commit -m "feat(channel): add ChannelTaskManager ledger and trunk_conversation_id binding support"
```

---

## Task 3: 主干-分支上下文双向桥接（Inline 原文注入 + Delta 增量 + Milestone 回流）

**Files:**
- Create: `src/main/java/com/mcc/webagent/channel/util/ChannelContextFormatter.java`
- Modify: `src/main/java/com/mcc/webagent/manager/TurnPersistenceManager.java`
- Modify: `src/main/java/com/mcc/webagent/manager/AgentStateManager.java`
- Test: `src/test/java/com/mcc/webagent/channel/util/ChannelContextFormatterTest.java` (新建)
- Test: `src/test/java/com/mcc/webagent/manager/AgentStateManagerTest.java`

- [ ] **Step 1: 编写 `ChannelContextFormatterTest` 与 `AgentStateManagerTest` 失败单测**

1. 新建 `src/test/java/com/mcc/webagent/channel/util/ChannelContextFormatterTest.java`，覆盖：
   - `formatRecentTrunkContext(messages, maxChars)`：保留 `sender` 块中的 `[发言人]` 标签，按时间正序输出 `<channel_recent_context>...</channel_recent_context>`，超长时优先保留最新消息并安全截断至 `maxChars` 以内；
   - `formatRecentTrunkDelta(deltaMessages, maxChars)`：无增量返回空串，有增量输出 `<recent_trunk_delta>...</recent_trunk_delta>`；
   - `formatTaskLedgerForRouter(tasks)` & `formatTaskListForUser(tasks)`：输出带 `#seq`、`mode`、`title`、`status` 的紧凑视图。
2. 在 `AgentStateManagerTest.java` 新增测试 `appendSummaryNoteShouldMaintainStrictUserAssistantAlternation()`：
   - 场景 A（空状态）：调用 `appendSummaryNote("group:qq_bot:g1", "chat-10", "产品Alice 已发布咖啡页 v1")` 后，保存的 `AgentState.context` 含 `[USER("[系统任务记录] ..."), ASSISTANT("已同步记录上述任务进展。")]` 两条交替消息；
   - 场景 B（已有 `[USER, ASSISTANT]`）：追加后为 4 条严格交替消息，不破坏原有 `summary` 字段。

- [ ] **Step 2: 运行单测确认失败（TDD 红灯）**

Run: `.\mvnw.cmd test -Dtest=ChannelContextFormatterTest,AgentStateManagerTest`
Expected: FAIL（`ChannelContextFormatter` 与 `appendSummaryNote` 尚未实现）。

- [ ] **Step 3: 实现 `ChannelContextFormatter`、`TurnPersistenceManager` 增量读/写方法与 `AgentStateManager.appendSummaryNote`**

1. 在 `TurnPersistenceManager.java` 新增 4 个轻量方法：
   - `listRecentMessages(Long conversationId, int limit)`：按 `id DESC LIMIT limit` 查询后翻转为时间正序返回；
   - `listMessagesAfterId(Long conversationId, Long afterMessageId, int limit)`：查询 `id > afterMessageId` 且按 `id DESC LIMIT limit` 后翻转为时间正序（若 `afterMessageId == null` 返回空列表）；
   - `findLatestMessageId(Long conversationId)`：查询当前会话最新一条 `chat_message.id`（无消息返回 `0L`）；
   - `insertMilestoneNoteMessage(Long conversationId, String noteText)`：以 `role = ASSISTANT`、`turnId = null`、`blocks = [{type:"text", source:"main", text: noteText}]`、`finishReason = STOP` 写入 `chat_message`，并原子递增 `chat_conversation.message_count` 与刷新 `last_message_at`（不修改会话标题）。

2. 在 `AgentStateManager.java` 新增 `appendSummaryNote(String agentUserKey, String sessionId, String summaryNote)`：

```java
/**
 * 向主干会话 {@link AgentState#getContext()} 追加一条分支任务里程碑记录（严格以 USER + ASSISTANT 成对写入，
 * 兼容空上下文及末尾为 ASSISTANT 的情况，彻底规避模型 API 角色交替校验 400 报错）。
 * <p>调用方须紧接着驱逐对应 {@code HarnessAgent} 的 JVM 内存状态缓存以立即生效。</p>
 */
public void appendSummaryNote(String agentUserKey, String sessionId, String summaryNote) {
    if (agentUserKey == null || agentUserKey.isBlank()
            || sessionId == null || sessionId.isBlank()
            || summaryNote == null || summaryNote.isBlank()) {
        return;
    }
    AgentStateStore stateStore = resolveStateStore();
    if (stateStore == null) {
        return;
    }
    Optional<AgentState> currentOpt = stateStore.get(agentUserKey, sessionId, AGENT_STATE_KEY, AgentState.class);
    List<Msg> context = currentOpt
            .map(AgentState::getContext)
            .map(ArrayList::new)
            .orElseGet(ArrayList::new);
    String summary = currentOpt.map(AgentState::getSummary).orElse(null);

    context.add(Msg.builder()
            .role(MsgRole.USER)
            .textContent("[系统任务记录] " + summaryNote.trim())
            .build());
    context.add(Msg.builder()
            .role(MsgRole.ASSISTANT)
            .textContent("已同步记录上述任务进展，后续对话我将直接衔接该背景信息。")
            .build());
    saveState(stateStore, agentUserKey, sessionId, summary, context);
}
```

3. 新建 `src/main/java/com/mcc/webagent/channel/util/ChannelContextFormatter.java`：
   - 纯静态工具类，封装提取 `ChatMessagePO` 文本与 `sender` 块标签的逻辑；
   - `formatRecentTrunkContext(List<ChatMessagePO> messages, int maxChars)`：包装在 `<channel_recent_context>\n...\n</channel_recent_context>\n\n`（从最新往回拼确保截断时优先保留最近讨论，再按正序输出）；
   - `formatRecentTrunkDelta(List<ChatMessagePO> deltaMessages, int maxChars)`：包装在 `<recent_trunk_delta>\n...\n</recent_trunk_delta>\n\n`；
   - `formatTaskLedgerForRouter(List<ChannelTaskPO> tasks)`：为 Slow Path Router 生成紧凑任务账本行（`#1 | PPT | 咖啡品牌发布会 | READY | ...`）；
   - `formatTaskListForUser(List<ChannelTaskPO> tasks)`：为 `/tasks` 命令生成用户可读任务清单（附 `#seq`、模式中文名、状态标签、标题、以及已发布链接）。

- [ ] **Step 4: 运行测试验证通过**

Run: `.\mvnw.cmd test -Dtest=ChannelContextFormatterTest,AgentStateManagerTest`
Expected: PASS（0 failures）。

- [ ] **Step 5: 提交 Task 3**

```bash
git add src/main/java/com/mcc/webagent/channel/util/ChannelContextFormatter.java \
  src/main/java/com/mcc/webagent/manager/TurnPersistenceManager.java \
  src/main/java/com/mcc/webagent/manager/AgentStateManager.java \
  src/test/java/com/mcc/webagent/channel/util/ChannelContextFormatterTest.java \
  src/test/java/com/mcc/webagent/manager/AgentStateManagerTest.java
git commit -m "feat(channel): add trunk-branch inline/delta context formatter and AgentState write-back"
```

---

## Task 4: Fast Path 指令路由器升级（`/tasks`、`#seq` 解析与新主题防误截）

**Files:**
- Modify: `src/main/java/com/mcc/webagent/channel/router/ChannelCommandRouter.java`
- Test: `src/test/java/com/mcc/webagent/channel/router/ChannelCommandRouterTest.java`

- [ ] **Step 1: 补充 `ChannelCommandRouterTest` 失败用例**

在 `ChannelCommandRouterTest.java` 新增测试覆盖：
1. `/tasks`、`任务列表`、`近期任务` → `ChannelCommandActionEnum.LIST_TASKS`；
2. `/web publish #2`、`/web publish #2 v1`、`/publish #2` → `PUBLISH_WEB_APP`（保留参数供服务层解析 `#taskSeq` 与可选 `v版本号`）；
3. **新主题防误截守卫**：当存在 `OUTLINE_DRAFT` 的 PPT 会话时，用户发「再帮我做一份四六级考试指导 PPT」或「帮我新建一个咖啡店网站」（含新任务触发词），Fast Path **不得**误判为 `CONTINUE_PPT_OUTLINE`，必须放行返回 `CONTINUE_CURRENT` 交给 Slow Path Router 准确判为 `START_PPT` / `START_WEB_APP`！
4. 当存在 `OUTLINE_DRAFT` 的 PPT 会话时，用户发「确认」「把第 3 页改成听力技巧」「换成商务钴蓝主题」仍由 Fast Path 0ms 命中 `CONTINUE_PPT_OUTLINE`。

- [ ] **Step 2: 运行单测确认失败（TDD 红灯）**

Run: `.\mvnw.cmd test -Dtest=ChannelCommandRouterTest`
Expected: FAIL（`/tasks` 与新主题防误截守卫尚未实现）。

- [ ] **Step 3: 更新 `ChannelCommandRouter.java`**

1. 新增 `TASK_LIST_ALIASES = List.of("任务列表", "近期任务", "查看任务")` 与 `/tasks` 匹配 → 返回 `LIST_TASKS`。
2. 在 `matchesPptOutlineContinuation(String text)` 顶部新增 `NEW_TASK_GUARD_KEYWORDS = List.of("再做", "再帮我做", "新建一个", "新做一个", "另外做", "重新做一个", "做个网页", "做个网站", "做一个网页", "做一个网站")`：若命中任何新任务触发词，直接返回 `false` 放行给 Slow Path Router！
3. 提供纯静态辅助方法 `parseExplicitTaskSeq(String rawText)`（识别诸如 `#2`、`#2 换成深蓝科技` 或 `/web publish #2` 中的正整数任务编号），供 `ChannelIngressServiceImpl` 复用。

- [ ] **Step 4: 运行测试验证通过**

Run: `.\mvnw.cmd test -Dtest=ChannelCommandRouterTest`
Expected: PASS（0 failures）。

- [ ] **Step 5: 提交 Task 4**

```bash
git add src/main/java/com/mcc/webagent/channel/router/ChannelCommandRouter.java \
  src/test/java/com/mcc/webagent/channel/router/ChannelCommandRouterTest.java
git commit -m "feat(channel): add /tasks fast-path command and new-topic guard in ChannelCommandRouter"
```

---

## Task 5: Slow Path 轻量 SuperAgent 意图路由器（`ChannelIntentRouter`）

**Files:**
- Create: `src/main/java/com/mcc/webagent/channel/router/ChannelIntentDecision.java`
- Create: `src/main/java/com/mcc/webagent/model/param/ChannelIntentRouteParam.java`
- Create: `src/main/java/com/mcc/webagent/channel/router/ChannelIntentRouter.java`
- Test: `src/test/java/com/mcc/webagent/channel/router/ChannelIntentRouterTest.java` (新建)

- [ ] **Step 1: 编写 `ChannelIntentRouterTest` 失败单测**

新建 `src/test/java/com/mcc/webagent/channel/router/ChannelIntentRouterTest.java`，覆盖 7 大关键场景：
1. **模型调用参数校验**：使用 `GenerateOptions` 显式关闭 `enable_thinking=false`、`enable_search=false`、`temperature=0.0`，槽位按 `router -> memory -> chat` 依次回退；
2. **全新主题 PPT/Web**：账本已有 `#1 咖啡发布会 PPT`，用户说「再帮我做一份四六级考试指导 PPT」→ 解析 JSON 返回 `START_PPT`（`targetTaskSeq == null`）；
3. **精准续接旧任务**：账本有 `#1 咖啡 PPT` 与 `#2 咖啡报名页 (WEB_APP)`，用户说「把咖啡报名页的按钮改成暖橙色」→ 解析 JSON 返回 `CONTINUE_TASK(targetTaskSeq=2)`；
4. **自然语言发布**：用户说「把咖啡报名页发布一下」→ 返回 `PUBLISH_WEB_APP(targetTaskSeq=2)`；
5. **代码硬校验防幻觉（Model Proposes, Code Decides）**：若模型幻觉返回 `CONTINUE_TASK(targetTaskSeq=99)`（99 不在当前窗口账本中），程序自动拦截降级为 `DIRECT_CHAT`（若存在多个同类型候选则降级为 `CLARIFY`）；
6. **低置信度与歧义反问**：模型返回 `CLARIFY`（`clarifyCandidates=[1, 3]`）且候选合法时原样保留供服务层反问；若 `START_PPT` 且 `confidence="low"` 则保守降级为 `DIRECT_CHAT`；
7. **异常与超时韧性**：模型抛出超时/网络异常或返回非法非 JSON 文本（含 Markdown 代码块包裹 ```json ... ``` 的宽容剥离测试）→ 合法 Markdown JSON 正常解析，异常/坏包一律安全降级为 `DIRECT_CHAT`，绝不中断主流程。

- [ ] **Step 2: 运行单测确认失败（TDD 红灯）**

Run: `.\mvnw.cmd test -Dtest=ChannelIntentRouterTest`
Expected: FAIL（`ChannelIntentRouter` 未定义）。

- [ ] **Step 3: 实现 `ChannelIntentDecision`、`ChannelIntentRouteParam` 与 `ChannelIntentRouter`**

1. `ChannelIntentDecision.java`（Java Record）：

```java
package com.mcc.webagent.channel.router;

import com.mcc.webagent.common.enums.ChannelIntentActionEnum;

import java.util.Collections;
import java.util.List;

/**
 * Slow Path 轻量 Router 的不可变决策结果（已经过程序确定性校验）。
 */
public record ChannelIntentDecision(
        ChannelIntentActionEnum action,
        Integer targetTaskSeq,
        String confidence,
        List<Integer> clarifyCandidateSeqs,
        String clarifyQuestion) {

    public ChannelIntentDecision {
        action = action != null ? action : ChannelIntentActionEnum.DIRECT_CHAT;
        confidence = (confidence != null && !confidence.isBlank()) ? confidence.trim().toLowerCase() : "medium";
        clarifyCandidateSeqs = clarifyCandidateSeqs != null ? List.copyOf(clarifyCandidateSeqs) : Collections.emptyList();
    }

    public static ChannelIntentDecision directChat() {
        return new ChannelIntentDecision(ChannelIntentActionEnum.DIRECT_CHAT, null, "high", Collections.emptyList(), null);
    }
}
```

2. `ChannelIntentRouteParam.java`：`@Data @Builder @NoArgsConstructor @AllArgsConstructor`，包含 `userText`、`recentTrunkMessages`、`recentTasks`、`chatScope`。
3. `ChannelIntentRouter.java`（`@Component @RequiredArgsConstructor`）：
   - 注入 `ModelFactory`、`WebAgentProperties`、`@Qualifier("jackson2ObjectMapper") ObjectMapper`；
   - Router 系统提示词写死 6 条领域铁律：
     1. 只输出严格单行 JSON，禁止输出多余解释文字；
     2. 只有当用户**明确表达要生成/制作 PPT 或网页应用**，或**明确指代某条已有任务进行修改/确认/换主题/发布**时，才选择非 `DIRECT_CHAT` 动作；日常问答、头脑风暴、讨论方案、总结前文一律选 `DIRECT_CHAT`；
     3. **绝对禁止把新主题塞进旧任务**：出现新主题或「再做一个 / 帮我做一份 XXX」时，必须输出 `START_PPT` 或 `START_WEB_APP`（`targetTaskSeq: null`）；
     4. 仅当用户明确指代某已有任务（提及标题关键词、任务编号 `#N`，或紧接唯一待确认任务发出修改/确认/发布词）时，才输出 `CONTINUE_TASK` 或 `PUBLISH_WEB_APP` 并填写对应的 `targetTaskSeq`；
     5. 存在多个同类型候选任务且用户指代含糊（如同时有咖啡 PPT 与四六级 PPT，用户只说「把刚才那份 PPT 换个主题」）时，必须输出 `CLARIFY` 并列出 `clarifyCandidateSeqs`；
     6. 绝不重写实现计划，不生成多余文本。
   - 槽位选择：`resolveRouterSlot()` 按 `cfg.getModelSlot()` → `ModelSlotEnum.MEMORY` → `ModelSlotEnum.CHAT` 降级；
   - 剥离可能出现的 ```json ... ``` 围栏后用 `jackson2` 解析，再执行程序硬校验（核对 `targetTaskSeq` 是否真实存在于 `param.getRecentTasks()`、校验 `PUBLISH_WEB_APP` 目标 `mode == web_app`、对 `confidence == "low"` 的新建动作保守退回 `DIRECT_CHAT`）。

- [ ] **Step 4: 运行测试验证通过**

Run: `.\mvnw.cmd test -Dtest=ChannelIntentRouterTest`
Expected: PASS（0 failures）。

- [ ] **Step 5: 提交 Task 5**

```bash
git add src/main/java/com/mcc/webagent/channel/router/ChannelIntentDecision.java \
  src/main/java/com/mcc/webagent/channel/router/ChannelIntentRouter.java \
  src/main/java/com/mcc/webagent/model/param/ChannelIntentRouteParam.java \
  src/test/java/com/mcc/webagent/channel/router/ChannelIntentRouterTest.java
git commit -m "feat(channel): implement lightweight non-thinking ChannelIntentRouter with deterministic guardrails"
```

---

## Task 6: 升级 `ChannelIngressServiceImpl` 为 SuperAgent 主干-分支双轨编排总控

**Files:**
- Modify: `src/main/java/com/mcc/webagent/service/impl/ChannelIngressServiceImpl.java`
- Test: `src/test/java/com/mcc/webagent/service/impl/ChannelIngressServiceImplTest.java`

- [ ] **Step 1: 扩展 `ChannelIngressServiceImplTest` 覆盖全部 v0.6.0 核心场景**

在 `ChannelIngressServiceImplTest.java` 中补充/更新以下核心自动化用例：
1. **常驻主干永不被覆盖 + 并发不阻塞**：先在主干聊 2 轮 → 启动 `task#1 (PPT)` → `task#1` 仍运行期间，未绑定群友发普通闲聊 → 路由进原有 `trunk_conversation_id`（不新建空白 Chat！不触发 `TURN_ACTIVE_CONFLICT`！不穿透 `PptModeHandler`！）；
2. **Inline 上下文注入（主干 → 新分支）**：启动 `START_PPT` / `START_WEB_APP` 时，校验 `InternalSubmitTurnParam.getPromptPrefix()` 包含 `<channel_recent_context>` 与主干近期原文（带 `[发言人]` 标签），且数据库保存的原始用户消息正文 `content` 不被污染；
3. **两份不同主题 PPT / Web 严格分家（咖啡 vs 四六级）**：群里先做 `#1 咖啡 PPT`，再由 Router 判定新主题 `START_PPT`「四六级考试指导」→ 必须新建 `task#2` 与全新 `conversationId`，绝不覆盖 `#1`；后续 Router 判定 `CONTINUE_TASK(taskSeq=1)` 改咖啡 PPT 时，必须复用 `#1` 的 `conversationId` 并附带 `<recent_trunk_delta>`；
4. **Milestone 双向回流 + JVM 状态缓存驱逐**：PPT 大纲生成、PPT `READY`、Web `v1` 构建就绪、`/web publish` 发布成功时，校验：
   - 更新对应 `channel_task` 的 `status`、`latestSummary`、`publicUrl`；
   - 向 `trunk_conversation_id` 调用 `turnPersistenceManager.insertMilestoneNoteMessage(...)`；
   - 当主干无活跃轮次时立即调用 `agentStateManager.appendSummaryNote(...)` + `harnessAgentExecutor.evictStateCache(AgentModeEnum.CHAT, ...)`；
   - 当主干正有活跃 Chat 轮次时，将摘要暂存 Redis `channel:trunk:pending:{trunkConvId}`，待下一次 Chat 轮次提交前自动排空并写入 `AgentState` + 驱逐缓存；
5. **`/tasks` 指令 & `/web publish #2` 点名发布 & `CLARIFY` 120s 续接**：
   - 发送 `/tasks` 0ms 返回任务列表卡片；
   - Router 返回 `CLARIFY([1, 3])` 时回复编号确认提示并写 Redis 120s；用户下一条回复 `"#1"` 或 `"1"` 时自动取出原请求并执行 `CONTINUE_TASK(1)`；
6. **`/new` 彻底重置**：同时清空 `trunk_conversation_id` 并归档当前窗口所有未归档 `channel_task`。

- [ ] **Step 2: 运行单测确认新用例失败（TDD 红灯）**

Run: `.\mvnw.cmd test -Dtest=ChannelIngressServiceImplTest`
Expected: FAIL（`ChannelIngressServiceImpl` 尚未接入双轨编排与新依赖）。

- [ ] **Step 3: 升级 `ChannelIngressServiceImpl.java`**

严格按照 `@RequiredArgsConstructor` 注入新增依赖：
- `ChannelTaskManager channelTaskManager`
- `ChannelIntentRouter channelIntentRouter`
- `TurnPersistenceManager turnPersistenceManager`
- `AgentStateManager agentStateManager`
- `HarnessAgentExecutor harnessAgentExecutor`

按以下清晰子方法拆分编排（每个方法短小、单一职责、零重复代码）：
1. **`ensureOrHealTrunkConversation(window, ownerUserId, agentUserKey)`**：
   - 加载 `channel_conversation_binding`，优先取 `trunkConversationId`（若空且旧 `activeConversationId` 为 `CHAT` 模式则自动兼容迁移回填）；
   - 若对应会话已在 Web 端被软删（404），自动清理指针并按需创建新 `CHAT` 主干会话。
2. **`resolveClarifyReplyIfPending(...)`**：
   - 在 Step D 之后检查 Redis `channel:clarify:{channel}:{appId}:{scope}:{chatId}:{extUserId}`；
   - 若存在待确认记录且用户回复匹配候选编号（如 `1` / `#1`）或某候选任务标题关键词，原子删除缓存并返回已确定的 `CONTINUE_TASK(seq)` / `PUBLISH_WEB_APP(seq)` + 原始用户需求文本！
3. **`routeMessageWithFastAndSlowPath(...)`**：
   - **未绑定群友**：跳过 Slow Path，除 `/bind`、`/help`、`/tasks`（允许只读查表或限制）、`/new`（有待确认大纲时保护）外，**硬裁决直通 `DIRECT_CHAT`** 进常驻主干；
   - **已绑定用户（DM / Group）**：
     1. 先走 `ChannelCommandRouter.route(...)`（Fast Path 0ms）：处理 `/new`、`/tasks`、`/ppt`、`/web`、`/web publish [#seq]`、以及唯一 15 分钟内 `OUTLINE_DRAFT` 任务的确认/修改词；
     2. 未命中显式指令且 `properties.getChannel().getRouter().isEnabled()` 时，读取主干最近消息 + 窗口最近 5 张活跃 `channel_task`，调用 `channelIntentRouter.route(...)`（Slow Path ~300ms）；
     3. Router 返回 `CLARIFY` → 写入 120s Redis 缓存并回复候选清单；
     4. Router 返回 `DIRECT_CHAT` / `START_PPT` / `START_WEB_APP` / `CONTINUE_TASK` / `PUBLISH_WEB_APP` → 进入统一的程序 Gate（校验群频控 + 校验目标任务存在性 + 校验 Web 会话未软删）。
4. **`executeTrunkChat(...)`**：
   - 先排空 Redis `channel:trunk:pending:{trunkConvId}` 暂存的里程碑摘要写入 `AgentState` + 驱逐 `CHAT` 缓存；
   - 提交主干 `CHAT` 轮次（群聊自动加 `[发言人: xxx] ` 前缀）。
5. **`executeNewBranchTask(...)`（`START_PPT` / `START_WEB_APP`）**：
   - 从主干读取最近 `trunkInlineMessages` 条消息格式化为 `<channel_recent_context>`，记录当前 `lastTrunkMsgId`；
   - 创建全新 `PPT` / `WEB_APP` 分支会话 + 插入新 `channel_task`（分配新 `#seq`，状态 `RUNNING`）；
   - 拼接 `promptPrefix = recentTrunkContext + (group ? speakerPrefix : "")`，提交分支轮次并秒回占位 ACK（携带任务编号如 `已收到，已为你开启任务 #2，正在处理 PPT…`）。
6. **`executeContinueBranchTask(...)`（`CONTINUE_TASK`）**：
   - 校验目标 `channel_task.conversationId` 仍有效（若 Web 端已删除则自动归档该任务卡并友好提示）；
   - 读取 `turnPersistenceManager.listMessagesAfterId(trunkConvId, task.getLastTrunkMsgId(), deltaMaxMessages)` 格式化为 `<recent_trunk_delta>`，更新 `task.lastTrunkMsgId` 为最新主干消息 ID 并置状态 `RUNNING`；
   - 提交分支轮次并秒回占位 ACK。
7. **`writeBackMilestoneToTrunk(...)`**：
   - 在 `deliverWebAppResult`、`deliverPptResult`（大纲 & Ready）、`handlePublishWebApp` 成功后统一调用：
     - 调用 `channelTaskManager.updateTaskProgress(...)` 更新任务卡状态、摘要、公开链接；
     - 调用 `turnPersistenceManager.insertMilestoneNoteMessage(trunkConvId, noteText)` 写入主干消息流；
     - 若 `!turnPersistenceManager.hasActiveTurn(trunkConvId)`，调用 `agentStateManager.appendSummaryNote(agentUserKey, trunkConv.getSessionId(), noteText)` 并立即调用 `harnessAgentExecutor.evictStateCache(AgentModeEnum.CHAT, agentUserKey, trunkConv.getSessionId())`；否则将 `noteText` 写入 Redis `channel:trunk:pending:{trunkConvId}`（TTL 1h）由下次 Chat 自动补偿。

- [ ] **Step 4: 运行单测验证全部通过**

Run: `.\mvnw.cmd test -Dtest=ChannelIngressServiceImplTest`
Expected: PASS（0 failures）。

- [ ] **Step 5: 提交 Task 6**

```bash
git add src/main/java/com/mcc/webagent/service/impl/ChannelIngressServiceImpl.java \
  src/test/java/com/mcc/webagent/service/impl/ChannelIngressServiceImplTest.java
git commit -m "feat(channel): upgrade ChannelIngressServiceImpl to trunk-branch SuperAgent router with write-back"
```

---

## Task 7: Spring 上下文集成测试、文档同步与全量回归验收

**Files:**
- Modify: `src/test/java/com/mcc/webagent/WebAgentApplicationTests.java`
- Modify: `docs/agent-architecture.md`
- Modify: `docs/README.md`

- [ ] **Step 1: 在 `WebAgentApplicationTests` 补充 `ChannelTaskMapper` Mock 并校验 `ChannelIntentRouter` Bean 装配**

在 `WebAgentApplicationTests.java` 新增：

```java
@MockitoBean
private ChannelTaskMapper channelTaskMapper;

@Autowired
private ChannelIntentRouter channelIntentRouter;
```

在 `contextLoads()` 中补充 `assertThat(channelIntentRouter).isNotNull();`。

- [ ] **Step 2: 同步更新架构文档与文档目录**

- 更新 `docs/agent-architecture.md`：记录 `v0.6.0`、补充 `channel_task` 任务账本表、Fast/Slow 双层 `ChannelIntentRouter`、常驻 `CHAT` 主干与分支双向回流机制；
- 更新 `docs/README.md`：补充本计划文档链接。

- [ ] **Step 3: 运行全量后端与前端自动化验证**

```powershell
# 1. 全量后端单元测试与 Spring Boot 上下文启动测试
.\mvnw.cmd test

# 2. 全量前端类型检查、Vitest 单元测试与生产打包
cd frontend; pnpm run typecheck; pnpm test; pnpm run build
```

Expected:
- 后端 `BUILD SUCCESS`，全部单元测试 0 Failures / 0 Errors；
- 前端 `vue-tsc` 0 报错、Vitest 全部通过、Vite build 成功。

- [ ] **Step 4: 上线前人工 DDL 与冒烟检查清单**

1. 在生产 PostgreSQL 执行 `docs/schema.sql` 中新增的 `alter table channel_conversation_binding add column if not exists trunk_conversation_id ...` 与 `create table if not exists channel_task ...`；
2. （可选）在服务器 `.env` 配置专用高速路由模型槽位（不配则自动回退 `memory` → `chat`，零强制新增配置项）：
   ```dotenv
   WEBAGENT_CHANNEL_ROUTER_ENABLED=true
   WEBAGENT_CHANNEL_ROUTER_MODEL_SLOT=router
   WEBAGENT_CHANNEL_ROUTER_TIMEOUT_SECONDS=5
   ```
3. 提交收尾文档并打 Tag `v0.6.0` 发布：
   ```bash
   git add src/test/java/com/mcc/webagent/WebAgentApplicationTests.java docs/agent-architecture.md docs/README.md
   git commit -m "docs(channel): update architecture docs and context tests for v0.6.0 SuperAgent router"
   git tag -a v0.6.0 -m "Release v0.6.0: SuperAgent IM Router, trunk-branch context continuity, and channel_task ledger"
   git push origin master v0.6.0
   ```
4. 线上冒烟 6 步验收：
   - 群聊先讨论「云南手冲咖啡发布会」细节 → 直接说「把刚才聊的做成 PPT」（免斜杠）→ 确认自动带入主干讨论细节并生成 `#1` 大纲（主题「米白雅致」）→ 回复「确认」收到 `.pptx`；
   - 在同一个群再说「再帮我做一份四六级考试详情指导 PPT」→ 确认自动新建 `#2` 分支（绝不覆盖 `#1`）；
   - `#2` 后台生成期间，用未绑定群友或本人问普通问题 → 确认主干 `CHAT` 秒回且不卡并发；
   - 发送 `/tasks` → 确认列出 `#1`、`#2` 清晰状态；
   - 说「把咖啡 PPT 换成深蓝科技主题」→ 精准命中 `#1`；说「把刚才那个 PPT 换个主题」（含糊）→ 触发 `CLARIFY` 反问，回复 `1` 后自动续接执行；
   - 说「做一个咖啡活动报名页」→ 构建完成后直接说「把咖啡报名页发布一下」→ 收到公网免登链接，随后问「刚才发布的链接再发一下」→ 主干 `CHAT` 准确回答。

---

## 附录：官方参考文档索引

| 主题 | 链接 |
| :--- | :--- |
| DeepSeek SuperAgent 与协同空间 Flock 实践 | https://aliyun.github.io/ai-agent-handbook/cases/personal-agent/deepseek-superagent.html |
| AgentScope Java 2.x Harness & StateStore | https://java.agentscope.io/v2/zh/docs/harness/architecture |
| 飞书开放平台官方长连接与 IM API | https://open.feishu.cn/document/ukTMukTMukTM/uUTNz4SN1MjL1UzM |
| QQ 开放平台机器人 Gateway 与 OpenAPI v2 | https://bot.q.qq.com/wiki/develop/api-v2/ |
