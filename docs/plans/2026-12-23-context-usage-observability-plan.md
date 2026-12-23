# 会话上下文占用、Token 用量统计与每日聚合重构实施方案（V4）

> **文档日期**：2026-12-23  
> **适用基线**：`web-agent`（`v0.8.9` · Java 21 · Spring Boot 4.1.1 · AgentScope Java `2.0.5` · PostgreSQL 15+ · Vue 3 / Pinia / Tailwind CSS v4）  
> **定位**：面向后续实施 Agent 直接执行的生产级**减法重构 + 可观测性落地**方案（1:1 对标 DeepSeek Harness 体验，同时清理历史死列、修补 `2.0.5` 工具计时与 TPS 采样缺陷）  
> **源码对标**：`deepseek-ai/deepseek-harness`（`dsh-session-stats`、`dsh-token-meter`、`StatsPills.tsx`、`ContextMeter.tsx`、`TurnUsagePanel.tsx`、Discussions `#7405`/`#10987`/`#11390`）与 `agentscope-ai/agentscope-java`（`v2.0.5` `ReActAgent`、`AgentEvent`、`MiddlewareBase`、`CompactionMiddleware`、`ChatModelBase`、Issues `#4269`/`#4429`）

---

## 1. 源码级问题诊断与架构第一性原理

### 1.1 现有代码与表结构的 6 个底层根因（含历史包袱清理）

1. **模型上下文窗口元信息缺失 & 压缩阈值硬编码割裂**：
   - `ModelFactory` 构造 `OpenAIChatModel` / `DashScopeChatModel` 时未调用 `builder.contextWindowSize(...)`，而 AgentScope `2.0.5` 内置 `ModelContextWindows` 未收录 `qwen4-max`、`qwen3.8-flash`、`deepseek-v4.1-flash-1017`，导致 `model.getContextWindowSize()` 恒返回 `0`；
   - `HarnessAgentExecutor` 硬编码 `COMPACTION_TRIGGER_TOKENS = 700_000`，后续接入多供应商模型下拉切换（128K / 200K / 256K / 1M）时，小窗口模型将无法触发压缩而直接溢出。
2. **`chat_turn` 历史死列堆积且冷热查询未分层**：
   - 全库核查证实 2 个现有列为 **0 生产读取**的历史包袱（`before_context_size` 与 `after_context_size` 仍分别服务于 `edit-last` 回滚与 `fork` 精确切片，予以保留）：
     - `usage_detail`：全库前后端 0 读取（原存分槽位 `{"chat":{...}}`）；
     - `tool_call_count`：全库生产代码 0 读取，前端不展示。
   - 同时 `docs/schema.sql` 文末仍残留废弃的 `usage_daily` / `seed_context` / 旧迁移注释；
   - 按查询模式分层：只有计费/活跃标量需要参与跨轮 SQL `GROUP BY` 聚合，单轮耗时/TTFT/Decode/上下文快照只在单会话详情与单条消息回显读取，绝不应把 12 个明细字段全部平铺成表列，也不应混塞进旧 `usage_detail`。
3. **上下文与遥测观测点选错层，且 `UsageAccumulator` 过于简陋**：
   - 旧 `UsageAccumulator` 仅在 `AgentEventMapper.handleModelCallEnd` 累加裸 `prompt/completion`，丢失缓存读写/推理 Token、步骤数、TTFT、decodeMs、TPS 与压缩/过滤后的真实请求上下文构成。
4. **工具计时起点错误、并行工具墙钟双算与 `exitCode` 恒空**：
   - `ToolCallTracker.PendingCall` 在 `TOOL_CALL_START`（LLM 刚开始吐 JSON 入参）即打点 `startMs`，将大段参数生成耗时误算入 `tool_call_log.cost_ms`；
   - 核验 AgentScope `2.0.5` `ReActAgent.java`（L3435-3555 / L3799-3843，对应上游 Issue `#4429`）：并行工具批次里 `executeToolCalls` 会等整批工具收敛后才遍历发射 `ToolResultEndEvent`。因此并行批次若简单累加 `sum(end - start)`，会导致 `llmMs + toolMs > elapsedMs`；同理 `PptLlmClient` 并发分页调用跑在 `generate_ppt_deck` 工具内部，若将其耗时再计入 `llmMs`，也会与 `toolMs` 双重叠加；
   - `AgentEventMapper.handleToolResultEnd` 恒传 `exitCode = null`，而 `TaskCircuitBreakerMiddleware` 已维护了 `EXIT_CODE_PATTERN`，未复用。
5. **单轮用量刷新即丢失 & `edit-last` 污染上下文锚点**：
   - `MessageVO` 无 `usage` 字段，刷新即丢失；`TurnPersistenceManager.finalizeTurnRecord` 膨胀至 9 个裸参数；
   - `edit-last` 回滚了 `AgentState` 并删了最后一对 `chat_message`，但保留了旧 `chat_turn`（账本不可删），导致新轮完成前或失败后，会话详情可能错取到**已回滚轮次**的旧上下文水位（对齐 DSH Discussion `#7405`）。
6. **前端 `overflow-hidden` 裁切 & 多消息 Popover 锚点冲突**：
   - `WorkspaceView.vue` 将 `<ChatStream />` 与 `<Composer />` 置于 `overflow-hidden` 容器；列表多条助手消息的弹层若共用 `anchor-name` 会全部锚到最后一条，且滚出视口可能悬空。

### 1.2 核心设计原则（融合 AgentScope `2.0.5` + DeepSeek Harness 最佳实践）

1. **只做减法重构，不做只增不减的堆叠**：
   - 物理删除 `chat_turn` 2 个真正 0 读取的死列（`usage_detail`、`tool_call_count`；保留 `before_context_size` 与 `after_context_size` 专供 `edit-last` / `fork` 切片），清理 `docs/schema.sql` 废弃注释，删除旧 `UsageAccumulator.java`；
   - `chat_turn` 严格冷热分离：**6 个 SQL 聚合标量列**（原有 `prompt_tokens` / `completion_tokens` + 新增 `cached_tokens` / `cache_creation_tokens` / `reasoning_tokens` / `step_count`）+ **1 个生命周期标记**（`rewound`）+ **1 个强类型 `telemetry jsonb` 列**（绑定纯 POJO `TurnTelemetryDTO`），删 2 加 6 净增仅 4 列，未来扩展新遥测指标零 DDL。
2. **绝不给 `Model` 套遥测装饰器，中间件保持 100% 无状态**：
   - `ModelFactory` 在构造期直接调用 `builder.contextWindowSize(...)`，`Model.getContextWindowSize()` 为全系统唯一窗口真源；`HarnessAgentExecutor.buildCompactionConfig` 显式按**主模型**窗口 70% 推导 `triggerTokens`（规避 `HarnessAgent.java` L2546 将 `compactionModel` 传入 `CompactionMiddleware` 导致 `triggerTokens(0)` 读错窗口的陷阱）；
   - 核验 `CompactionMiddleware.java`（`v2.0.5` L175）：框架在 `onReasoning` 阶段已完成压缩重建，且在 `reasonWithRecovery` 中以 `if (!(event instanceof ModelCallStartEvent)) partial.set(true)` 保护溢出紧急重试（`ModelRequestPreparer` Issue `#4269` 属 `2.1+`，`2.0.5` 中 `onModelCall` 看到的就是压缩与驱逐后的最终报文）；
   - 因此新增 **~25 行完全无状态的 `RequestContextMiddleware`（`order = -100`）**，在 `onModelCall` 中**原地增强 `ModelCallStartEvent.metadata`**（写入 `RequestContextSnapshot`），零可变状态、零 `RuntimeContext` 偷渡、零 `TurnExecutionContext` 侵入、100% 保护溢出紧急压缩重试。
3. **单一纯事件投影状态机 + 墙钟并集 + TPS 抗失真门槛**：
   - 对标 DSH `session-stats` / `token-meter`，引入 `TurnTelemetryProjection.apply(AgentEvent, ModelSlotEnum)` 与 `MessageBlockAccumulator`、`ToolCallTracker` 三路平级并列于 `AgentEventMapper` 之下；
   - **工具耗时（Wall-Clock Union）**：`TurnTelemetryProjection` 维护 `activeToolCallIds` 活跃集合，在集合 `0 → 1` 记录 `toolWindowStartMs`、`1 → 0` 累加 `eventTimeMs - toolWindowStartMs`，彻底解决并行工具与 `2.0.5` 批次发射导致的 `toolMs` 虚高，数学恒满足 **`llmMs + toolMs <= elapsedMs`**；
   - **PPT 子流水线语义**：`PptLlmClient` 运行在 `generate_ppt_deck` 工具内部（其墙钟已完整计入 `toolMs`），因此 `recordAuxiliaryCall(...)` **只汇入 Token、步数与有效 decode TPS，绝不把并发子调用时间再重复累加到 `llmMs`，也绝不覆盖外层 `context`**；
   - **根治 DSH 已知 TPS 虚高 Bug（DSH Discussions `#10987` / `#11390`）**：单步仅在满足 **`stepDecodeMs >= 50L && contentDeltaCount >= 2 && outputTokens > 0`** 时才纳入 `decodeMs` / `decodeTokens` 采样（未达门槛的步骤照常计入 `steps`、`llmMs`、`ttftMs`、`outputTokens`），彻底消除短 `tool_call` 单帧打包导致的数千~数万 `tok/s` 伪影。

---

## 2. 冻结的改造边界与架构取舍

- **本次落地（5 个模块）**：
  1. **O1**：`chat_turn` 减法重构 + 增量 DDL（删 3 死列，增 4 聚合标量 + `rewound` + `telemetry jsonb` + `idx_turn_user_time`，清理文末死注释）与 `ModelSlot.contextWindow` 原生窗口注入；
  2. **O2**：`com.mcc.webagent.agent.telemetry` 独立领域包（删除旧 `UsageAccumulator`）、无状态 `RequestContextMiddleware`、补齐 5 类 `ContentBlock` 的 `ContextBreakdownEstimator`、`TurnTelemetryProjection`（活跃区间并集 `toolMs` + TPS 采样门槛）、公共 `ToolOutputParser` 复用 `EXIT_CODE_PATTERN`（限 `execute`）、`ToolCallTracker` 真计时与 `exitCode`、动态 70% Compaction 阈值、`PptLlmClient` 并发汇入；
  3. **O3**：`TurnFinalizeParam` 重构 9 参落盘、`editLastTurn` 标记 `rewound = true`、`TurnTelemetryAssembler` 纯无状态投影器、`ConversationDetailVO.telemetry`、`MessageVO.usage`（1 次批量查询）、`ChatTurnMapper` PostgreSQL 端 `GROUP BY` 每日聚合（最多返回 90 行）与 `GET /api/users/usage/daily?days=14`；
  4. **O4**：前端 1:1 DSH 三胶囊 + 三弹层（`SessionStatsDock.vue`，原生 `popover="auto"` + CSS Anchor Positioning 渐进增强）、`ChatStream.vue` 助手消息尾部可点击单轮用量弹层（唯一锚点名 + `position-visibility: anchors-visible` + 滚动收起）、个人中心 `ProfileDialog.vue` 新增「用量统计」标签页（`UserUsagePanel.vue`）；
  5. **O5**：同步更新 `docs/agent-architecture.md` 与全量前后端自动化测试。
- **明确不做**：
  - 不做模型费用/价格估算（纯 Token 口径）；
  - 不在输入框内展示当前模型名（留给后续多供应商下拉切换；未来 `order = 0` 切模型中间件替换 `input.model()` 后，`RequestContextMiddleware(order = -100)` 零改造自动适配）；
  - 上下文弹层严格保持 `系统提示词` / `工具定义` / `对话消息` 3 项；
  - 不新建 `usage_daily` 冗余汇总表（直接对 `chat_turn` 走 `idx_turn_user_time` 在 PostgreSQL 端 `GROUP BY` 聚合，最多返回 90 行）。
- **透明取舍说明**：
  - 后台极低频 `compact` / `memory` 辅助调用（合计 `< 1%`）在 AgentScope `2.0.5` 中绕过 `onModelCall`，不为 `< 1%` 污染纯 `Model` 层；压缩后下一轮主请求的上下文回落会被 100% 精准捕获；
  - AgentScope `2.0.5` 并行工具批次内，单条 `tool_call_log.cost_ms` 受框架 `#4429` 限制等于批次收敛耗时（单工具步仍 100% 精确；轮次/会话级 `toolMs` 经由活跃区间并集在并行场景也 100% 精确），未来升级 AgentScope `2.0.6+` 后单工具并行审计耗时自动精确，无需改业务代码。

---

## 3. 整体架构与统一计算口径

### 3.1 单向数据流

```mermaid
flowchart TD
    subgraph L1["Layer 1：纯协议与模型元信息（无状态单例，零装饰器）"]
        Props["WebAgentProperties.ModelSlot (+contextWindow)"]
        Factory["ModelFactory -> builder.contextWindowSize(...)"]
        FutureSwitch["未来多供应商切换中间件 (onModelCall order=0)"]
    end

    subgraph L2["Layer 2：无状态事件流元数据增强（~25 行纯中间件）"]
        ReqMid["RequestContextMiddleware (onModelCall order=-100)"]
        EventStream["AgentScope 原生 Flux of AgentEvent (createdAt + ChatUsage + metadata)"]
    end

    subgraph L3["Layer 3：AgentEventMapper 下三路正交纯折叠器（单一事件源）"]
        Blocks["MessageBlockAccumulator (UI 消息块折叠)"]
        Tools["ToolCallTracker (TOOL_RESULT_START -> END + 仅 execute exitCode)"]
        Proj["TurnTelemetryProjection (墙钟并集 toolMs + 采样门槛 TPS + Context)"]
        Ppt["PptLlmClient (Token/步数/TPS 汇入，不重复计 llmMs，不改主上下文)"]
    end

    subgraph L4["Layer 4：冷热分离 chat_turn 单一真源账本"]
        DB["chat_turn (6 标量 + rewound + 强类型 telemetry jsonb) & tool_call_log"]
        SqlAgg["ChatTurnMapper PG 原生 GROUP BY (最多返回 90 行)"]
        Assembler["TurnTelemetryAssembler (会话聚合排除 rewound 上下文 + 单轮 + 补空日)"]
        API["SSE usage 增量帧 / ConversationDetailVO / MessageVO / UserDailyUsageVO"]
    end

    subgraph L5["Layer 5：Vue 3 前端 (1:1 对标 DSH)"]
        Dock["SessionStatsDock.vue (3 胶囊 + Top Layer popover 3 弹层)"]
        TurnPop["ChatStream.vue (唯一锚点可点击单轮用量弹层 + anchors-visible)"]
        Daily["UserUsagePanel.vue (个人中心 用量统计 Tab)"]
    end

    Props --> Factory --> ReqMid
    FutureSwitch -.->|"未来无缝接入"| ReqMid
    ReqMid -->|"原地增强 ModelCallStartEvent.metadata"| EventStream
    EventStream --> Blocks
    EventStream --> Tools
    EventStream --> Proj
    Ppt -->|"recordAuxiliaryCall"| Proj
    Tools -->|"costMs + exitCode"| DB
    Proj -->|"状态跃迁时实时推帧"| API
    Proj -->|"TurnFinalizeParam 终态落盘"| DB
    DB --> SqlAgg --> Assembler --> API
    DB --> Assembler
    API --> Dock
    API --> TurnPop
    API --> Daily
```

### 3.2 统一数学口径（AgentScope `ChatUsage` 子集语义 & DSH 对齐 + 防失真修正）

AgentScope `2.0.5` 中，`cachedTokens` 与 `cacheCreationTokens` 是 `inputTokens` 的子集，`reasoningTokens` 是 `outputTokens` 的子集，严禁重复累加：

| 指标 | 公式 / 规则 | 黄金示例校验 |
|---|---|---|
| `cacheReadTokens` | `max(0, usage.getCachedTokens())` | `2,411,392` |
| `cacheWriteTokens` | `max(0, usage.getCacheCreationTokens())` | `0`（为 0 时隐藏该行） |
| `uncachedInputTokens` | `max(0, inputTokens - cacheReadTokens - cacheWriteTokens)` | `95,075` |
| `outputTokens` | `max(0, usage.getOutputTokens())`（已含 `reasoningTokens`） | `23,620` |
| `billedInputTokens` | `uncachedInputTokens + cacheReadTokens + cacheWriteTokens`（`= inputTokens`） | `2,506,467` |
| `totalTokens` | `billedInputTokens + outputTokens` | `2,530,087`（`2.5M tok`） |
| `缓存命中率` | `billedInputTokens > 0 ? Math.round(cacheReadTokens * 100 / billedInputTokens) : null` | `96%` |
| `工具调用用时（toolMs）` | 活跃工具集合 `0→1` 起始、`1→0` 结算（Wall-Clock Union），恒满足 `llmMs + toolMs <= elapsedMs` | `15.6 秒` |
| `TTFT 平均` | `ttftSteps > 0 ? ttftMs / ttftSteps : null` | `7.2 秒` |
| `输出速度（TPS）` | 仅纳入 `stepDecodeMs >= 50ms && contentDeltaCount >= 2 && outputTokens > 0` 的有效步：`Math.round(decodeTokens / (decodeMs / 1000))` | `81 tok/s` |
| `上下文占用率` | `clamp(Math.round(usedTokens * 100 / contextWindow), 0, 100)`，其中 `usedTokens` 锚定主模型最新未回滚（`rewound = false`）实测 `inputTokens` | `~90.4K / 1M` → `9%` |
| `上下文三段色条宽` | 总填充宽度 = 实测 `percent%`；3 段宽 = `percent * breakdown[k] / sum(breakdown)`，过滤 `width <= 0` 的段 | 灰（系统提示词）/ 紫（工具定义）/ 蓝（对话消息） |
| `edit-last 语义` | 旧轮 `chat_turn.rewound = true`：每日聚合保留全部消耗，会话上下文锚点跳过 `rewound = true` | 账本不丢、水位不脏 |
| `PPT 模式语义` | `PptLlmClient` 子调用汇入 Token、步数与有效 TPS，**不重复累加 `llmMs`**（已计入外层 `toolMs`），**不覆盖主上下文** | 时间不双算、水位不污染 |

---

## 4. 分模块实施方案

### 模块 O1：数据库减法重构 DDL 与纯模型窗口元信息

**目标**：清理 `chat_turn` 3 个历史死列与 `schema.sql` 废弃注释，采用“6 聚合标量 + `rewound` + 强类型 `telemetry jsonb`”冷热分离结构，并让每个 `Model` 原生携带真实 `contextWindowSize`。

- **涉及文件**：
  - `docs/schema.sql`
  - `src/main/java/com/mcc/webagent/config/WebAgentProperties.java`
  - `src/main/resources/application.yaml`
  - `deploy/.env.example`
  - `src/main/java/com/mcc/webagent/agent/model/ModelFactory.java`

- **关键设计**：
  1. **`docs/schema.sql`** 与独立迁移脚本 **`docs/2026-12-23-chat-turn-telemetry-migration.sql`**（同步更新 `chat_turn` 建表定义、删除文末废弃的 `usage_daily` / `seed_context` 注释块，并在独立迁移脚本提供幂等 DDL + 存量 `step_count` 回填 DML）：
     ```sql
     -- 1) 清理历史零读取死列（保留 before_context_size 与 after_context_size 专供 edit-last / fork 切片）
     alter table chat_turn drop column if exists usage_detail;
     alter table chat_turn drop column if exists tool_call_count;

     -- 2) 新增 4 个参与 SQL GROUP BY 每日聚合的标量列 + 回滚标记 + 1 个强类型遥测 JSONB
     alter table chat_turn add column if not exists cached_tokens         int     not null default 0;
     alter table chat_turn add column if not exists cache_creation_tokens int     not null default 0;
     alter table chat_turn add column if not exists reasoning_tokens      int     not null default 0;
     alter table chat_turn add column if not exists step_count            int     not null default 0;
     alter table chat_turn add column if not exists rewound               boolean not null default false;
     alter table chat_turn add column if not exists telemetry             jsonb;

     -- 3) 用户每日用量聚合索引
     create index if not exists idx_turn_user_time on chat_turn (user_id, created_at desc);
     ```
  2. **`WebAgentProperties.ModelSlot`** 新增 `private int contextWindow = 0;`；`application.yaml` 与 `deploy/.env.example` 为 `chat` / `task` / `memory` / `ppt` / `router` / `compact` 补齐 `context-window` 配置（默认 `1000000`）。
  3. **`ModelFactory`**：
     - `buildOpenAiModel` 与 `buildDashScopeModel` 在 `slot.getContextWindow() > 0` 时直接调用 `builder.contextWindowSize(slot.getContextWindow())`（**零装饰器**）；
     - `ResolvedModel` 增加 `int contextWindow`（保留旧 4 参构造器委托兼容既有单测；优先级：`slot.getContextWindow() > 0` → `model.getContextWindowSize() > 0` → `1_000_000`）。

---

### 模块 O2：无状态事件增强中间件、纯事件投影状态机与底层修复

**目标**：建立独立高内聚的 `com.mcc.webagent.agent.telemetry` 包，彻底移除旧 `UsageAccumulator`，实现活跃区间并集 `toolMs`、抗失真 TPS 采样、完整 5 类块上下文估算及 `execute` 退出码复用提取。

- **涉及文件**：
  - **新增** `src/main/java/com/mcc/webagent/agent/telemetry/ContextBreakdown.java`
  - **新增** `src/main/java/com/mcc/webagent/agent/telemetry/ContextBreakdownEstimator.java`
  - **新增** `src/main/java/com/mcc/webagent/agent/telemetry/RequestContextSnapshot.java`
  - **新增** `src/main/java/com/mcc/webagent/agent/telemetry/TurnTelemetryProjection.java`
  - **新增** `src/main/java/com/mcc/webagent/agent/middleware/RequestContextMiddleware.java`
  - **新增** `src/main/java/com/mcc/webagent/common/util/ToolOutputParser.java`（统一封装仅针对 `execute` 工具的 `EXIT_CODE_PATTERN` 提取）
  - **删除** `src/main/java/com/mcc/webagent/agent/event/UsageAccumulator.java`
  - **修改** `src/main/java/com/mcc/webagent/agent/middleware/TaskCircuitBreakerMiddleware.java`（复用 `ToolOutputParser`）
  - **修改** `src/main/java/com/mcc/webagent/agent/event/ToolCallTracker.java`
  - **修改** `src/main/java/com/mcc/webagent/agent/event/AgentEventMapper.java`
  - **修改** `src/main/java/com/mcc/webagent/agent/mode/HarnessAgentExecutor.java`
  - **修改** `src/main/java/com/mcc/webagent/processor/ppt/PptLlmClient.java`

- **关键设计**：
  1. **`ContextBreakdown` & `ContextBreakdownEstimator`**（全量覆盖 5 类内容块，防止 Task 模式比例失真）：
     - 密度规则：CJK 字符按 `0.7` token/字、ASCII/JSON 按 `0.25` token/字，`ROLE_OVERHEAD = 4`、`BLOCK_OVERHEAD = 4`；
     - 完整遍历 `Msg.getContent()`：
       - `TextBlock`：估算 `text` + `BLOCK_OVERHEAD`；
       - `ThinkingBlock`：估算 `thinking` + `BLOCK_OVERHEAD`；
       - `ToolUseBlock`：估算 `name` + `id` + 序列化 `input`（优先 `JsonUtils` / 轻量 Map 遍历）+ `content` + `TOOL_CALL_OVERHEAD(8)`；
       - `ToolResultBlock`：估算 `name` + `id` + 递归估算内部 `output` 全部 `ContentBlock` + `TOOL_RESULT_OVERHEAD(8)`；
       - `ImageBlock` / `DataBlock`（图片/媒体）：保守固定 `+512` token（修复 `TokenCounterUtil` 默认 5 token 的严重低估）；
     - 严格 3 项归类：`systemTokens`（全部 `MsgRole.SYSTEM`）、`toolsTokens`（`List<ToolSchema>` 的 `name` + `description` + `parameters` JSON）、`messageTokens`（全部非 `SYSTEM` 消息）。
  2. **`RequestContextMiddleware`**（~25 行完全无状态，`order() = -100`）：
     - `onModelCall` 中基于最终 `ModelCallInput` 构造 `RequestContextSnapshot.from(input).toMetadataMap()`，在 `next.apply(input).doOnNext(...)` 中原地挂载到 `ModelCallStartEvent.withMetadataEntry("request_context", metadata)`；
     - 绝不插入非 `ModelCallStartEvent` 事件（100% 保护 `CompactionMiddleware` 溢出紧急压缩重试）。
  3. **`TurnTelemetryProjection`**（纯事件状态机，单监视器锁保证多字段原子性，支持注入 `Clock` 零 `sleep` 确定性测试）：
     - 常量采样门槛：`MIN_DECODE_MS_FOR_TPS = 50L`、`MIN_DELTAS_FOR_TPS = 2`；
     - `synchronized boolean apply(AgentEvent event)`（返回 `true` 时触发实时 SSE `USAGE` 增量推帧）：
       - `MODEL_CALL_START`：打开 `openStep(replyId, eventTimeMs, firstTokenTimeMs=null, contentDeltaCount=0)`；从 `metadata["request_context"]` 刷新 `latestModelName`、`latestContextWindow`、`latestBreakdown`；返回 `false`；
       - 内容增量（非空 `THINKING_BLOCK_DELTA` / `TEXT_BLOCK_DELTA` / `TOOL_CALL_DELTA` / `TOOL_CALL_START`）：若 `openStep != null`，首帧记录 `firstTokenTimeMs = eventTimeMs`，且每次非空 delta 使 `openStep.contentDeltaCount++`；返回 `false`；
       - `MODEL_CALL_END`：关闭 `openStep`：
         - 计算 `llmMs += max(0, endTimeMs - openStep.startTimeMs)`（若无 `MODEL_CALL_START` 的遗留单测回退 `usage.getTime()`）；
         - 若 `openStep.firstTokenTimeMs != null`：`ttftMs += max(0, firstTokenTimeMs - startTimeMs)`、`ttftSteps++`；且**仅当 `stepDecodeMs >= 50L && openStep.contentDeltaCount >= 2 && outputTokens > 0`** 时才累加 `decodeMs += stepDecodeMs`、`decodeTokens += outputTokens`；
         - 若 `usage != null`：`steps++`，按子集语义累加四桶 Token + `reasoningTokens`，刷新 `contextTokens = input > 0 ? input : breakdown.total()` 与 `contextWindow`；返回 `true`；
       - `TOOL_RESULT_START`：`if (activeToolCallIds.isEmpty()) toolWindowStartMs = eventTimeMs; activeToolCallIds.add(callId);` 返回 `false`；
       - `TOOL_RESULT_END`：`activeToolCallIds.remove(callId);` 当 `activeToolCallIds.isEmpty() && toolWindowStartMs > 0` 时结算 `toolMs += max(0, eventTimeMs - toolWindowStartMs); toolWindowStartMs = -1L;` 返回 `true`；
     - `synchronized void recordAuxiliaryCall(ChatUsage usage, long ttftMs, long decodeMs, int contentDeltaCount)`：
       - 专供 `PptLlmClient` 并发子调用：累加 Token、步数与达门槛的 TPS 样本（`decodeMs >= 50 && contentDeltaCount >= 2 && output > 0`），**绝不累加 `llmMs`**（防与外层 `toolMs` 双算），**绝不修改 `contextTokens`/`contextWindow`/`latestBreakdown`**；
     - `synchronized void close(long endTimeMs)`：终态收尾（中断步若已有首字则补齐 `llmMs`/`ttftMs`，若 `activeToolCallIds` 非空则截断结算 `toolMs`，置 `closed = true`）；
     - `toTelemetryDto()`：生成强类型纯 POJO `TurnTelemetryDTO` 用于 `chat_turn.telemetry jsonb` 持久化；
     - `toUsageFrameData(long elapsedMs)`：生成标准 SSE `usage` 帧载荷（兼容 `promptTokens` / `completionTokens` / `elapsedMs`，补充 `cachedTokens` / `cacheCreationTokens` / `reasoningTokens` / `turnStats` / `context`）。
  4. **`ToolOutputParser` + `ToolCallTracker` + `AgentEventMapper`**：
     - `ToolOutputParser.extractExecuteExitCode(String toolName, String output)` 统一复用 `^Exit code:\s*(-?\d+)` 正则且**严格仅当 `toolName == "execute"` 时解析**（供 `TaskCircuitBreakerMiddleware` 与 `ToolCallTracker` 共享）；
     - `ToolCallTracker` 移除构造即计时的 `startMs`，改由 `TOOL_RESULT_START` 打点 `execStartMs`（遗留无 `TOOL_RESULT_START` 单测由 `registerArgsAndTryStart` 兜底），`complete(...)` 计算 `costMs` 并调用 `ToolOutputParser` 填充 `CompletedCall.exitCode()`；
     - `AgentEventMapper` 彻底卸载旧 `UsageAccumulator` 与无消费的 `toolCallCount()`，改持有 `TurnTelemetryProjection`，简化 `handleAgentEvent(AgentEvent event, EventSourceEnum defaultSource)`（去除不再需要的 `ModelSlotEnum usageSlot` 透传），在 `telemetryProjection.apply(event)` 返回 `true` 时实时推送增量 SSE `USAGE` 帧。
  5. **`HarnessAgentExecutor` & `PptLlmClient`**：
     - `HarnessAgentExecutor.createBaseBuilder` 仅增加 `.middleware(new RequestContextMiddleware())` 一行；`executeWithAgent` 直接调用简化后的 `ctx.eventMapper().handleAgentEvent(event, EventSourceEnum.MAIN)`；
     - `HarnessAgentExecutor.buildCompactionConfig` 基于主模型真实 `contextWindow` 按 70% 动态推导 `triggerTokens`（1M → `700_000`，128K → `89_600`）；
     - `PptLlmClient.invokeStructuredModel` 统计流式 `firstTokenNs`、`endNs`、`contentDeltaCount`，调用 `eventMapper.telemetry().recordAuxiliaryCall(...)` 与 `eventMapper.emitUsageSnapshot()`。

---

### 模块 O3：持久层重构、PostgreSQL 原生聚合与读模型 API

**目标**：清理 `ChatTurnPO` 死字段与 `finalizeTurn` 多余查库，`edit-last` 标记 `rewound` 隔离上下文锚点，每日用量走数据库端 `GROUP BY` 聚合。

- **涉及文件**：
  - **新增** `src/main/java/com/mcc/webagent/model/dto/TurnTelemetryDTO.java`（纯 POJO，映射 `chat_turn.telemetry jsonb`，含 `ContextBreakdownDTO` 嵌套为独立类 `ContextBreakdownDTO.java` 遵循 §3.2 禁止 DTO 嵌套静态内部类规约！）
  - **新增** `src/main/java/com/mcc/webagent/model/dto/ContextBreakdownDTO.java`
  - **新增** `src/main/java/com/mcc/webagent/model/dto/DailyUsageAggDTO.java`（承载 PostgreSQL `GROUP BY` 返回的日聚合行，纯 POJO）
  - **修改** `src/main/java/com/mcc/webagent/model/po/ChatTurnPO.java`（删 3 死字段，增 4 标量 + `rewound` + `TurnTelemetryDTO telemetry`）
  - **新增** `src/main/java/com/mcc/webagent/model/param/TurnFinalizeParam.java`
  - **修改** `src/main/java/com/mcc/webagent/mapper/ChatTurnMapper.java`（新增 1 条只读 `@Select` 按日 `GROUP BY` 聚合查询，最多返回 90 行）
  - **修改** `src/main/java/com/mcc/webagent/manager/TurnPersistenceManager.java`（重构 `finalizeTurnRecord(TurnFinalizeParam)` + 新增 `markTurnsRewoundFrom(Long conversationId, Long fromTurnId)`）
  - **修改** `src/main/java/com/mcc/webagent/service/impl/TurnServiceImpl.java`（删去多余 `afterContextSize` 查库，接入 `TurnFinalizeParam`，`rewindConversationBeforeMessage` 标记 `rewound = true`）
  - **新增** 纯 POJO VO（位于 `src/main/java/com/mcc/webagent/model/vo/`，全部独立顶层类，零内部类，零业务逻辑）：
    - `ContextBreakdownVO.java`
    - `ContextUsageVO.java`
    - `TurnUsageVO.java`
    - `SessionTelemetryVO.java`
    - `UsageBucketVO.java`
    - `DailyUsagePointVO.java`
    - `UserDailyUsageVO.java`
  - **新增** `src/main/java/com/mcc/webagent/common/util/TurnTelemetryAssembler.java`
  - **修改** `src/main/java/com/mcc/webagent/model/vo/ConversationDetailVO.java` & `MessageVO.java`
  - **修改** `src/main/java/com/mcc/webagent/service/impl/ConversationServiceImpl.java`
  - **新增** `src/main/java/com/mcc/webagent/service/UserUsageService.java` & `UserUsageServiceImpl.java`
  - **修改** `src/main/java/com/mcc/webagent/controller/UserController.java`

- **关键设计**：
  1. **`TurnPersistenceManager` & `TurnServiceImpl`**：
     - `TurnPersistenceManager.finalizeTurnRecord(TurnFinalizeParam)` 一次性更新终态状态、4 标量 Token/步数、`elapsedMs`、`errorCode`、`modelId`（若有运行期观测到的 `latestModelName`）及强类型 `TurnTelemetryDTO telemetry`；
     - 删除 `TurnServiceImpl.finalizeTurn` 中不再存在的 `afterContextSize` 查库；
     - `TurnServiceImpl.rewindConversationBeforeMessage` 中，当 `lastUserMsg.getTurnId() != null` 时调用 `persistenceManager.markTurnsRewoundFrom(convDTO.getId(), lastUserMsg.getTurnId())` 将被回滚的 `chat_turn` 置为 `rewound = true`。
  2. **`ChatTurnMapper` PostgreSQL 原生按日聚合 SQL**：
     ```sql
     SELECT to_char(created_at AT TIME ZONE 'Asia/Shanghai', 'YYYY-MM-DD') AS day,
            COUNT(*) AS turn_count,
            COALESCE(SUM(step_count), 0) AS step_count,
            COALESCE(SUM(prompt_tokens), 0) AS prompt_tokens,
            COALESCE(SUM(completion_tokens), 0) AS completion_tokens,
            COALESCE(SUM(cached_tokens), 0) AS cached_tokens,
            COALESCE(SUM(cache_creation_tokens), 0) AS cache_creation_tokens,
            COALESCE(SUM(reasoning_tokens), 0) AS reasoning_tokens
       FROM chat_turn
      WHERE user_id = #{userId}
        AND created_at >= #{since}
      GROUP BY 1
      ORDER BY 1 ASC
     ```
     - 命中 `idx_turn_user_time (user_id, created_at desc)`，完全不扫描 `telemetry jsonb`，数据库最多返回 90 行；统计范围包含 `rewound = true`（真实消耗不丢账）。
  3. **`TurnTelemetryAssembler`**（纯静态无状态投影器）：
     - `toMessageUsage(ChatTurnPO)` → `TurnUsageVO`（历史 `telemetry == null` 记录优雅降级）；
     - `aggregateSession(List<ChatTurnPO>, Long excludeActiveTurnId)` → `SessionTelemetryVO`：
       - 排除当前 `RUNNING` 的 `activeTurnId` 防刷新重连双算；
       - 全部 Token / 步数 / 耗时用 `long` 累加；
       - **`context` 快照只从未回滚（`!Boolean.TRUE.equals(turn.getRewound())`）的终态轮次中取最新一条 `contextTokens > 0` 的记录**，彻底避免 `edit-last` 污染上下文水位；
       - 无任何有效步骤且无 Token 时返回 `null`。
     - `assembleUserDaily(List<DailyUsageAggDTO> rows, int days, ZoneId zone)` → `UserDailyUsageVO`：仅做 `O(days)` 连续日期零填充及 `today` / `summary` 汇总。
  4. **`ConversationServiceImpl`**（不改构造器签名）：
     - `getConversationDetail` 复用已注入的 `turnMapper` 装配 `ConversationDetailVO.telemetry`（保留旧 5 参构造器兼容既有单测）；
     - `getMessages` 收集本页 `assistant` 消息非空 `turnId`，**1 次 `turnMapper.selectBatchIds`** 批量回填 `MessageVO.usage`（零 N+1）。
  5. **`UserController` & `UserUsageService`**：
     - `GET /api/users/usage/daily?days=14`（`days` 默认 `14`，限幅 `1..90`），在 `UserUsageServiceImpl` 内通过 `UserContextUtils.requireUserId()` 鉴权（符合 §3.2 第 8 条规约）。

---

### 模块 O4：前端 1:1 DSH 底栏、单轮用量弹层与每日统计

**目标**：视觉密度、格式与交互 1:1 对标 DSH 三张截图，用原生 Top Layer `popover="auto"` + CSS Anchor Positioning（含唯一锚点名与滚动可见性防悬空）解决 `overflow-hidden` 与滚动列表痛点。

- **涉及文件**：
  - `frontend/src/types/sse.ts`
  - `frontend/src/types/conversation.ts`
  - `frontend/src/api/conversation.ts`
  - `frontend/src/api/user.ts`
  - **新增** `frontend/src/utils/telemetry.ts`
  - `frontend/src/stores/conversation.ts`
  - `frontend/src/stores/turn.ts`
  - **新增** `frontend/src/components/SessionStatsDock.vue`
  - `frontend/src/components/Composer.vue`
  - `frontend/src/components/ChatStream.vue`
  - **新增** `frontend/src/components/UserUsagePanel.vue`
  - `frontend/src/components/ProfileDialog.vue`
  - `frontend/src/views/WorkspaceView.vue`
  - `frontend/src/style.css`

- **关键设计**：
  1. **`frontend/src/utils/telemetry.ts`**（纯函数格式化与合成）：
     - `formatCompactTokens(n)`、`formatExactTokens(n)`、`formatDurationZh(ms)`、`computeCacheHitPercent(cacheRead, billedInput)`、`computeContextSegments(usedTokens, contextWindow, breakdown)`（总宽锚定实测 `usedTokens / contextWindow`，3 段按比例切分并过滤 `width <= 0` 的段）、`mergeLiveTelemetry(baseline, streamingUsage)`。
  2. **Store 协同**：
     - `conversationStore` 新增 `sessionTelemetry`（`selectConversation` 水合，`startNewDraft`/`resetState` 清零）与 `mergeCompletedTurnTelemetry(usage)`；
     - `turnStore` 在 `turn_end` 时原子合并进基线再清空 `streamingUsage`，确保数字无闪烁无缝衔接。
  3. **`SessionStatsDock.vue`**（挂载于 `Composer.vue` 卡片正下方）：
     - 无统计数据时保持轻提示文案；有数据时居中渲染 3 胶囊行（均使用唯一锚点名 `--stats-dock-activity` / `--stats-dock-usage` / `--stats-dock-context`）：
       - **会话统计**（`steps > 0`）：`[Gauge] {turns} 轮 {steps} 步`（`decodeMs > 0` 时 `· {tps} tok/s`）→ 弹层仅展示非零项（`模型用时`、`工具调用用时`、`首 token 平均（TTFT）`、`输出速度（TPS）`）；
       - **Token 用量**（`totalTokens > 0`）：`[Database] {compactTotal} tok · 缓存命中 {hitRate}%` → 弹层展示精确总量、`缓存命中`、`未缓存输入`、`缓存读取`、条件 `缓存写入`、`输出`；
       - **上下文占用**（有有效 `context`）：14×14 SVG 环形进度条（`r=5.5`, `-90deg` 起）+ `{percent}%` → 弹层展示 `上下文已用 {percent}%`、`~{compactUsed} / {compactWindow}`、三色堆叠条及严格 3 行图例（`系统提示词` 灰 / `工具定义` 紫 / `对话消息` 蓝，数值带 `~` 前缀）。
     - **现代 Web Popover 工程规范（遵循 Modern Web Guidance & 2026 Baseline）**：
       - 原生 **`popover="auto"`** 渲染到 Top Layer，免疫 `WorkspaceView.vue` 的 `overflow-hidden` 裁切，原生支持 light-dismiss、`Esc` 关闭与互斥；
       - 在 `@supports (position-area: block-start)` 下使用逻辑关键字 `position-area: block-start center` + `position-try-fallbacks: flip-inline, flip-block` + `position-visibility: anchors-visible`；不支持的旧浏览器走轻量 `getBoundingClientRect()` 防溢出 `fixed` 回退；无 `togglePopover` 的 Happy-DOM 单测回退 Vue 受控态；
       - 独立声明 `@starting-style` + `transition-behavior: allow-discrete` + `overlay` 与 `@media (prefers-reduced-motion: reduce)`；按钮使用 `<button type="button" :aria-expanded>`，弹层使用 `role="dialog"` + `aria-label`（不滥用 `role="menu"`），数值启用 `tabular-nums`。
  4. **`ChatStream.vue` 助手回复单轮用量可点击弹层**（1:1 对标 DSH `TurnUsagePanel.tsx`）：
     - 助手消息操作栏渲染 `[Database] 用量 {compactTotal} tok` 按钮，**按消息 ID 绑定唯一锚点名（`--turn-usage-anchor-${msg.id}`）**，避免多条消息锚点冲突；
     - 弹层声明 `position-visibility: anchors-visible` 且在 `ChatStream` 滚动容器触发 `scroll` 时主动关闭当前打开的单轮用量弹层，杜绝消息滚出视口后弹层悬空挡住顶栏/输入框；
     - 展示精确总计、`缓存命中`、`未缓存输入`、`缓存读取`、条件 `缓存写入`、`输出` 及可选思考 Token 标注，刷新后由 `MessageVO.usage` 完整保留。
  5. **`UserUsagePanel.vue`**（挂入 `ProfileDialog.vue` 第 4 标签「用量统计」）：
     - 切入 Tab 时懒加载 `fetchUserDailyUsage(days)`；支持 `近 7 天 / 14 天 / 30 天` 切换 + 刷新、4 张纯 Token 概览卡（今日用量、周期总用量、平均缓存命中、轮次/步数）、零依赖纯 CSS/SVG 三色堆叠日柱图及每日明细紧凑列表。

---

### 模块 O5：文档同步

- **涉及文件**：`docs/agent-architecture.md`
- 同步更新 `chat_turn` 减法重构后的冷热分离结构（删去死列描述，新增 `telemetry jsonb` 与 `rewound`）、`com.mcc.webagent.agent.telemetry` 领域包、`RequestContextMiddleware`、`Model.contextWindowSize` 与动态 70% 压缩阈值、`GET /api/users/usage/daily` 及前端 `SessionStatsDock` / `UserUsagePanel` 组件索引。

---

## 5. 单元测试、构建与验收清单

实施完成后需补齐并全部通过以下验证：

1. **后端单元测试（`mvn test`）**：
   - **新增 `RequestContextMiddlewareTest`**：验证 `order() == -100`；原地增强 `ModelCallStartEvent.metadata`（不插入非 `ModelCallStartEvent` 事件以保护 `CompactionMiddleware` 溢出重试）；读取 `input.model().getContextWindowSize()` 与后压缩 `messages`/`tools`；多线程无状态并发零串扰。
   - **新增 `TurnTelemetryProjectionTest`**：零 `Thread.sleep`，用精确 `createdAt` 的真实 `AgentEvent` 序列确定性验证：
     - `llmMs`、`ttftMs`/`ttftSteps`（思考/正文/工具首字）；
     - **TPS 采样门槛**：验证短单帧工具调用（`stepDecodeMs < 50ms` 或 `contentDeltaCount < 2`）被过滤不污染 TPS，而正常多帧生成准确计算 TPS；
     - **并行工具活跃区间并集（Wall-Clock Union）**：验证 3 个重叠并行工具只计算真实并集墙钟耗时（`llmMs + toolMs <= elapsedMs`）；
     - `ChatUsage` 子集四桶拆分、Compaction 后上下文回落、中断收尾 `close()` 以及 `recordAuxiliaryCall` 不累加 `llmMs` 且不覆盖主上下文。
   - **新增 `ContextBreakdownEstimatorTest`**：验证 `TextBlock`、`ThinkingBlock`、`ToolUseBlock`（含入参 JSON）、`ToolResultBlock`（含长输出）、`ImageBlock`（+512）与 `ToolSchema` 3 项拆解比例准确。
   - **新增 `ToolOutputParserTest`**：验证仅 `execute` 工具匹配首行 `Exit code: <n>`，`read_file`/`web_fetch` 正文含 `Exit code: 1` 不误提取。
   - **新增 `TurnTelemetryAssemblerTest`**：验证整会话聚合（排除活跃 `RUNNING` 轮防双算、**跳过 `rewound = true` 轮次的上下文锚点但保留已消耗 Token**）、单轮消息 `usage` 映射、`UserDailyUsageVO` 连续日期零填充与 `today`/`summary` 汇总。
   - **更新 `AgentEventMapperTest`、`HarnessAgentExecutorMemoryIsolationTest`、`PptServiceImplTest`、`ConversationServiceImplTest`、`TurnServiceEditLastTest`**（验证 `edit-last` 触发 `markTurnsRewoundFrom`），并 **新增 `UserUsageServiceImplTest`**。
2. **前端测试与生产构建（在 `frontend/` 执行 `pnpm run test && pnpm run build`）**：
   - **新增 `frontend/tests/sessionStatsDock.spec.ts`**：
     - DSH 三张截图真实数据黄金用例回归（`95,075 + 2,411,392 + 23,620 = 2,530,087`，缓存命中 `96%`，`~90.4K / 1M` → `9%` 且 3 色段比例正确）；
     - 覆盖 `SessionStatsDock.vue` 三胶囊展示、三弹层互斥展开/关闭、条件隐藏 `cacheWriteTokens == 0` 与非零活动行、空会话隐藏底栏；
     - 覆盖 `ChatStream.vue` 多条助手消息各自独立唯一锚点名与单轮用量弹层展开、流式增量合并与刷新保留；
     - 覆盖 `UserUsagePanel.vue` 懒加载、7/14/30 天切换与空态。
   - 全量既有前端单测与 TypeScript + Vite 生产打包全部通过。
3. **上线前与端到端人工核验**：
   - PostgreSQL 手工执行模块 O1 幂等减法 + 增量 SQL；
   - 实测 `chat` / `task` / `ppt` 三模式：确认底栏 3 胶囊实时推进、3 弹层与单轮用量弹层在浅/深色、分屏窄宽与消息列表滚动下无裁切不悬空、`llmMs + toolMs <= elapsedMs`、工具调用步不出现 TPS 虚高、`edit-last` 后上下文水位不脏、个人中心「用量统计」7/14/30 天聚合准确。
