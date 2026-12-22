# Task 运行时压缩、记忆、泛化提示词与双引擎沙箱优化方案

> **文档日期**：2026-12-23  
> **适用基线**：`web-agent`（Java 21 · Spring Boot 4.1.1 · AgentScope Java `2.0.5`）  
> **定位**：面向后续开发 Agent 执行的精简高 ROI 改造方案（兼顾通用泛化与持续迭代）

---

## 1. 问题诊断摘要（日志 + DB 实证）

基于 `chat-61`、`chat-64`、`chat-65` 运行轨迹与 `agentscope-harness-2.0.5` 字节码分析，当前性能与体验瓶颈集中在 4 个根因：

1. **Compaction 死循环（占 55%+ 耗时与数百万无效 Token）**：
   - 未显式配置 `CompactionConfig`，框架默认按 **`triggerMessages = 50`** 硬触发（与 1M 模型窗口无关，25 次工具调用即撞线）；
   - 默认复用主思考模型且调用时 `GenerateOptions = null`，响应含 `ThinkingBlock`，命中 `ConversationCompactor$SummaryCollection` 的 `sawNonText = true` 硬拦截，导致连续几十轮 `Rejected summary` 死循环。
2. **`MEMORY.md` 污染膨胀**：
   - `HarnessAgentExecutor` 使用 `MemoryConfig.FlushTrigger.always()`，每轮任务结束都强制将临时沙箱排障、旧工具规则（如已禁用的 `write_file` 绝对路径）、渠道排版限制刷进跨会话共享 `MEMORY.md`（膨胀至 14.5KB），反向误导新会话。
3. **提示词过简、工具名不一致且缺乏通用工程纪律**：
   - `TASK_SYSTEM_PROMPT` 误写 `load_skill`（实际注册 `load_skill_through_path`），未清晰统一相对路径/目录约定与 `write_files` 批量写入规范，也缺少“合并命令、超时控制、够好即交付与止损换路”的通用约束，导致简单任务也出现几十轮碎片化探查或无止境微调。
4. **双引擎环境断层与网关超时/熔断盲区**：
   - AgentRun AIO 基础镜像缺少 `agent-browser`、中文字体及部分常用 Python 文档/绘图库，模型每次进沙箱都盲探并现装；
   - `AgentRunSandboxStrategy` 未联动 `exec-timeout-seconds`，且 `execute` 超时/502 异常返回 `state=SUCCESS` 文本，绕过了 `TaskCircuitBreakerMiddleware`。

---

## 2. 冻结的高 ROI 改造边界

- **本次落地（5 项）**：Compaction 配置与非思考装饰器、Memory 按模式收紧与自定义 `flushPrompt`、高泛化 `TASK_SYSTEM_PROMPT` + 策略级极简环境卡片、超时与熔断器补齐、离线 AgentRun ACR 定制镜像配方。
- **明确不做（保持改动面克制）**：
  - 不改 `.cnb.yml`（AgentRun 定制镜像在阿里云 ACR 离线手动构建一次即可，不拖慢 CI）；
  - 不做 OSS Skill 投影缓存提速；
  - 不做历史 MinIO 旧桶 `NoSuchBucket` 兼容降级（后续人工清库）。

---

## 3. 分模块实施方案

### 模块 T1：Compaction 配置 + `compact` 槽位 + `NonThinkingModelDecorator`

**目标**：1M 上下文不再在 50 条消息早熟压缩，且彻底杜绝思考模型触发 `Rejected summary`。

- **涉及文件**：
  - `src/main/java/com/mcc/webagent/common/enums/ModelSlotEnum.java`
  - `src/main/java/com/mcc/webagent/config/WebAgentProperties.java`
  - `src/main/java/com/mcc/webagent/agent/model/ModelFactory.java`
  - **新增** `src/main/java/com/mcc/webagent/agent/model/NonThinkingModelDecorator.java`
  - `src/main/java/com/mcc/webagent/agent/mode/HarnessAgentExecutor.java`
  - `src/main/resources/application.yaml` & `deploy/.env.example`

- **关键设计**：
  1. **新增可选 `compact` 槽位**：`ModelSlotEnum.COMPACT("compact")`，`application.yaml` 与 `.env.example` 增加 `webagent.models.slots.compact`（未单独配时在 `HarnessAgentExecutor` 通过 `modelFactory.resolveFirstAvailable("compact", "memory", "chat")` 自动降级，优先推荐配置非思考模型）。
  2. **新增 `NonThinkingModelDecorator implements Model`**：
     - 全方法委托底层 `Model`（含 `getModelName`、`getContextWindowSize`、`supports*`）；
     - `stream(messages, tools, options)` 中强制合并 `enable_thinking = false`、`enable_search = false` 到 `GenerateOptions`；
     - 在响应 `Flux<ChatResponse>` 上作为防线过滤掉 `ThinkingBlock`（重建保留 `id`/`usage`/`metadata`/`finishReason` 的 `ChatResponse`，并丢弃仅含思考块的空中间帧）。
  3. **在 `HarnessAgentExecutor.createBaseBuilder(...)` 显式装配固定常量默认值**（不暴露多余配置项）：
     ```java
     CompactionConfig compactionConfig = CompactionConfig.builder()
             .triggerMessages(0) // 关闭 50 条消息盲目触发
             .triggerTokens(700_000) // 1M 上下文 70% 触发压缩
             .keepMessages(24)
             .flushBeforeCompact(spec.mode() == AgentModeEnum.CHAT)
             .model(new NonThinkingModelDecorator(compactModel))
             .build();
     builder.compaction(compactionConfig);
     ```

---

### 模块 T2：长期记忆按模式收紧 + 自定义精简 `flushPrompt`

**目标**：保留 `chat` 模式对用户偏好的自然沉淀，彻底切断 `task`/`ppt` 沙箱执行流水账对 `MEMORY.md` 的污染。

- **涉及文件**：
  - `src/main/java/com/mcc/webagent/common/constant/AgentPromptConstant.java`
  - `src/main/java/com/mcc/webagent/agent/mode/HarnessAgentExecutor.java`（固定 30 分钟限流常量 `CHAT_MEMORY_FLUSH_MIN_GAP`）

- **关键设计**：
  1. **按 `spec.mode()` 区分 `FlushTrigger`**：
     - `AgentModeEnum.CHAT`：`MemoryConfig.FlushTrigger.throttled(Duration.ofMinutes(30))` + 自定义 `flushPrompt`；
     - `AgentModeEnum.TASK` / `AgentModeEnum.PPT`：`MemoryConfig.FlushTrigger.never()`（仅靠显式 `memory_save` 在用户明确表达偏好时按需写入）。
  2. **`memory` 模型同样套 `NonThinkingModelDecorator`**：避免后台记忆提炼/合并因思考模式耗时或输出干扰。
  3. **自定义 `MEMORY_FLUSH_PROMPT` 必须遵守 AgentScope 解析契约**：
     - 实测 `MemoryFlushManager.DEFAULT_FLUSH_PROMPT` 依赖两个硬协议，**自定义时必须原样保留**：
       - 无值得长期记忆的内容时，**必须精确返回 `NO_REPLY`**（否则会被当成有效内容追加写入 `memory/YYYY-MM-DD.md`）；
       - 有内容时仅输出精简 Markdown bullet list，不复述 `MEMORY.md` 已有条目。
     - 约束内容范围：**仅提取**用户身份、长期稳定偏好、常用称呼、长期项目背景与明确要求记住的事实；**严禁记录**临时沙箱环境/路径、命令报错与排障过程、单次任务产物统计、以及 IM/Web 渠道格式约束。

---

### 模块 T3：高泛化 `TASK_SYSTEM_PROMPT` 重构 + 策略级极简环境卡片

**目标**：打造通用工作 Agent 提示词，**禁止对着某一次任务（如 PDF）或某一个偏门二进制做负向补丁**；通过策略接口正面告知环境事实，让模型少盲探、稳交付、懂止损。

- **涉及文件**：
  - `src/main/java/com/mcc/webagent/common/constant/AgentPromptConstant.java`
  - `src/main/java/com/mcc/webagent/strategy/sandbox/SandboxProviderStrategy.java`
  - `src/main/java/com/mcc/webagent/strategy/sandbox/DockerSandboxStrategy.java`
  - `src/main/java/com/mcc/webagent/strategy/sandbox/AgentRunSandboxStrategy.java`
  - `src/main/java/com/mcc/webagent/strategy/sandbox/SandboxProviderExecutor.java`
  - `src/main/java/com/mcc/webagent/agent/mode/TaskModeHandler.java`

- **关键设计**：
  1. **策略接口新增方法**：`SandboxProviderStrategy#environmentGuide()`（经 `SandboxProviderExecutor#resolveEnvironmentGuide()` 注入 `TaskModeHandler` 拼入最终 systemPrompt，零 `if-else`）：
     - **`DockerSandboxStrategy#environmentGuide()`**（~8 行纯事实）：工作区根目录（默认 `/workspace`）、预装 Node 20 / Python 3 / 通用办公与数据依赖 / `agent-browser`（直连本地 Chromium）、当前网络模式（`none` 无外网 vs 受控联网）。
     - **`AgentRunSandboxStrategy#environmentGuide()`**（~8 行纯事实）：工作区根目录（默认 `/tmp/workspace`）、预装 Node 20 / Python 3 / 通用办公与数据依赖、内置 Chrome CDP 端口 `127.0.0.1:9222` 常驻（使用 `agent-browser` 时可直接 `--cdp 9222` 复用常驻浏览器）。
     - 原则：**只声明核心已有能力**；未列出的工具/库允许模型按需用 1 次合并命令探测，不写死黑名单。
  2. **重塑 `TASK_SYSTEM_PROMPT`**（精炼通用，约 20~25 行）：
     - **角色定位**：结果导向的通用任务执行专家，以最短可靠路径交付可用结果（覆盖文档分析、Office/PDF/Markdown 报告、数据制图、网页采集、代码脚本与 Vue 交互应用）。
     - **工具名修正**：`load_skill` → **`load_skill_through_path`**。
     - **路径与批量写入统一**：
       - 工作区读写一律使用**相对路径**；中间脚本/临时文件放 `scratch/`，最终交付物放 `output/`；
       - 新建或覆写文件统一优先使用 `write_files` 批量落盘（严禁传 `/` 开头绝对路径），局部修改用 `edit_file`。
     - **通用执行与止损纪律**：
       - 合并相关探测与批处理，避免碎片化高频 `execute`；
       - 单次 `execute` 避免超长串行循环，网络请求加超时上限，**严禁使用 `sleep` 轮询后台任务**；
       - **够好即交付 & 止损原则**：产物完成一次基本自检（文件非空、核心内容/图表完整、无报错）即调 `publish_workspace_files` 交付；同一子问题排障或样式微调不超过 2 轮，受阻则切换替代方案或交付当前可用版本并清晰说明取舍；
       - **工具边界**：纯文本网页阅读优先 `web_fetch`，需要完整渲染/截图/交互再使用沙箱浏览器；Vue 交互应用先 `init_web_app` 再 `stage_web_preview`。

---

### 模块 T4：稳定性补齐（AgentRun 超时联动 + `execute` 文本级错误熔断）

**目标**：避免长命令因默认超时被误杀，且让网关 502 / 非 0 退出码真正触发死循环保护。

- **涉及文件**：
  - `src/main/java/com/mcc/webagent/strategy/sandbox/AgentRunSandboxStrategy.java`
  - `src/main/java/com/mcc/webagent/agent/middleware/TaskCircuitBreakerMiddleware.java`

- **关键设计**：
  1. **超时对齐**：`AgentRunSandboxStrategy#createSpec()` 中读取 `properties.getSandbox().getExecTimeoutSeconds()`，合理配置 `options.setReadTimeoutSeconds(...)`（避免低于执行超时或被过短默认值提前截断）。
  2. **熔断器识别 `execute` 文本级失败**：
     - 现状：`SandboxBackedFilesystem` 捕获 `execute` 异常后返回 `ToolResultState.SUCCESS` + 错误文本（如 `Exit code: 1`、`HTTP 502`、`TimeoutException`），导致 `TaskCircuitBreakerMiddleware` 每次都被重置计数为 0；
     - 改造：在 `TaskCircuitBreakerMiddleware` 中，若工具为 `execute` 且即使 `state == SUCCESS`，当结果文本满足 **非 0 退出码（`Exit code: <非0>`）** 或包含 **沙箱传输失败特征（`HTTP 502` / `Bad Gateway` / `TimeoutException` / `Timeout on blocking read` / `AgentRun MCP` 错误）** 时，纳入连续同类错误指纹计数（达到阈值触发熔断）。

---

### 模块 T5：高 ROI 精简 AgentRun 离线镜像配方（不进 CI）

**目标**：消除 AgentRun 运行时临时装依赖与缺中文字体问题，只装高 ROI 通用组件。

- **涉及文件**：
  - **新增** `deploy/agentrun/Dockerfile`（独立于 `builder-image/`，避免影响 `.cnb.yml` 内容哈希缓存，仅离线/阿里云 ACR 手动构建使用，**不修改 `.cnb.yml`**）

- **精简安装清单（已剔除低 ROI 的 `websocket-client` 与 `pypdfium2`）**：
  - 基础镜像参数化：`ARG BASE_IMAGE=<阿里云 AgentRun AIO 基础镜像>`；
  - 系统层：`fonts-noto-cjk` + `fontconfig` + `fc-cache -fv`；
  - Node 全局层：`npm install -g agent-browser`（确保在全局 `PATH` 可直接调用）；
  - Python 通用办公与数据层（在 AIO 已有 `numpy/pandas/openpyxl/python-docx/Pillow/requests` 基础上补齐）：`matplotlib`、`seaborn`、`pypdf`、`reportlab`、`markdown`、`python-pptx`；
  - 顺手清理 `pip` 的 `global.user=true` 冲突，保证运行时偶尔按需 `pip install` 一把通过。

---

## 4. 单元测试与验证清单

实施 Agent 完成后需补齐并全部通过以下测试与检查：

1. **新增/更新单元测试**：
   - `NonThinkingModelDecoratorTest`：验证强制注入 `enable_thinking=false` / `enable_search=false`、过滤流式响应中的 `ThinkingBlock` 且保留 `TextBlock` 与 `finishReason`/`usage`。
   - `HarnessAgentExecutorMemoryIsolationTest`：验证 `CHAT` 模式使用 `throttled` + 自定义 `flushPrompt`（含 `NO_REPLY`）、`TASK`/`PPT` 模式使用 `FlushTrigger.never()`、且 `CompactionConfig` 为 `triggerMessages=0` + `triggerTokens>0` + 非思考装饰器包装模型。
   - `SandboxProviderExecutorTest`：验证 `DockerSandboxStrategy` / `AgentRunSandboxStrategy` 各自返回非空环境卡片，且不包含过拟合黑名单。
   - `TaskModeHandlerScratchTest` / `TaskSandboxAndToolsTest`：验证系统提示词包含 `load_skill_through_path`、当前引擎环境卡片、相对路径与 `write_files` 规范。
   - `TaskCircuitBreakerMiddlewareTest`（新增或补充）：验证 `execute` 返回 `state=SUCCESS` 但正文含 `HTTP 502` / `TimeoutException` / 相同非 0 退出码报错连续 5 次时正确熔断，而正常 `Exit code: 0` 会清零计数。
2. **文档同步**：按项目规范同步更新 `docs/agent-architecture.md`（新增 `compact` 槽位、Compaction 策略与双引擎环境卡片说明）。
3. **验证命令**：
   ```bash
   mvn test
   ```
   并在上线后用一条实际任务（如文档分析/Word 报告或网页转 PDF）核对日志：确认不再出现 `Rejected summary` 死循环、50 条消息内零误触发压缩、`MEMORY.md` 不再被沙箱日志污染。
