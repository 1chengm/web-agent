# Epsilon（web-agent）Task Agent 性能优化、PTC 架构与 KV-Cache 调优复盘

> 文档版本：`v0.10.5`（2026-12-26）  
> 适用范围：Task 工作模式（`TaskModeHandler`）、双引擎沙箱（Docker / 阿里云 AgentRun）、上下文驱逐/压缩与 KV-Cache 保护、PTC（Programmatic Tool Calling）编排执行  
> 定位：记录 2026-12-21 至 2026-12-26 生产日志与数据库复盘中暴露的真实性能瓶颈、踩坑清单、业界官方最佳实践参考与架构权衡，作为后续人工与 AI 迭代调优的权威基线。

---

## 一、生产实测基线与暴露的核心问题

通过对生产 PostgreSQL（`chat_turn`、`tool_call_log`、`user_quota_ledger`）、后端日志（`web_agent_backend-20261223005155.log`、`web_agent_backend-20261223032917.log`、`web_agent_backend-20261224010858.log`）与宿主机监控（`118.24.57.135`，3.6G RAM / 0 Swap）交叉核对，对比同一站点（`aliyun.github.io/ai-agent-handbook`）上的 4 次真实任务执行：

| 对比维度 | `#53 / Turn 182`（基准丝滑） | `#69 / Turn 210`（`v0.10.3`） | `#70 / Turn 211`（`v0.10.3`） | `#71 / Turn 214`（`v0.10.4`） |
|---|---|---|---|---|
| **执行模型** | `qwen4-max` | `deepseek-v4.1-flash-1214` | `deepseek-v4.1-flash-1214` | `deepseek-v4.1-flash-1214` |
| **任务内容** | 单页静态图（9 张 `<img>`）→ 16 页 PDF | 3 章合并 + 11 张动态 Mermaid → 49 页 PDF | 同左 | 同左 |
| **沙箱引擎** | 本地 Docker | 本地 Docker（3.6G / 0 Swap） | 本地 Docker（3.6G / 0 Swap） | 本地 Docker（已含国内 PyPI 与 `pymupdf<2`） |
| **结果状态** | `DONE`（交付成功） | `ERROR`（`PROCESS_RESTART` 崩服） | `STOPPED`（人工强停） | `DONE`（撞满 `maxIters=80` 截断，需补 1 轮交付） |
| **总耗时** | **6m 10s**（有效 ~4m） | ~9m 30s 后进程崩溃 | **17m 18s**（1,038s） | **16m 43s**（1,003s） |
| **工具调用次数** | 23 次 | 38 次（`execute` 28 次） | 39 次（`execute` 35 次） | **81 次**（`execute` 69 次） |
| **`<1s` 碎探测占比** | — | **60.5%**（23 / 38） | **64.1%**（25 / 39） | **54.3%**（44 / 81） |
| **原始 Prompt Token** | 64.4 万 | — | 134.9 万（97% 缓存命中，折算扣减 330,671） | **638.1 万**（97.7% 缓存命中） |
| **耗时主要去向** | 1 次 pip 超时 2m + 正常抓取导出 4m | `pip` 超时 180s + Chromium OOM 拖垮 JVM | 4 次 `pip install pymupdf` 超时 **600s+** | 工具 510s + **81 轮 LLM 思考往返 493s** |

### 核心问题收敛（5 大根因）

1. **只做了 Prompt 软口号，未真正激活 DeepSeek V4.1 的 PTC 后训练分布**
   - `v0.10.3` 仅在 `TASK_SYSTEM_PROMPT` 里写了 10 行文字和 3 行伪代码，底层依然平铺暴露 19 个原生 JSON Schema 工具（且没有 `run_code` 工具与 TypeScript `.d.ts` SDK 声明）。
   - 在 `deepseek-v4.1-flash-1214` 的后训练先验中，看到 `execute(command)` + 19 个原子工具即命中 **Standard Mode**，于是本能退化成“交互式终端 REPL”模式：每次发 1 条 100ms 碎命令，触发 5~15 秒深度思考，**近一半总耗时全烧在 LLM 往返税上**。
2. **缺乏运行时步数感知，引发“初版完成却无限精修撞上限”**
   - `Turn #214` 在第 31 步（`#856`）就已生成完整 49 页 PDF，但因模型完全不知道已耗步数，继续围绕 Mermaid 宽图换行、横竖页混排自发返工 **50 步**（重打 6 遍 49 页 PDF），直到第 81 步撞满 `maxIters = 80` 被框架强行截断，连 `publish_workspace_files` 都来不及调用。
3. **高频刚需缺少开箱即用能力，每次从零手写 CDP 轮子**
   - 沙箱内 `agent-browser pdf` 强制 Letter 尺寸、忽略 CSS `@page { size: A4 }` 且无打印参数；
   - `#53`、`#69`、`#70`、`#71` 四次任务均被迫绕开 `agent-browser pdf`，现场查 `--help`、装 `websocket-client`/`websockets`、手写 `cdp.py`/`pdf_render.py` 调 Chrome CDP `Page.printToPDF`，每次白耗 8~15 轮调用，且反复另起 Chromium 进程打爆内存。
4. **`EVICTION_MAX_RESULT_CHARS` 与 `WebFetchAgentTool` 上限自相矛盾**
   - `WebFetchAgentTool` 对外声明上限 `MAX_ALLOWED_CHARS = 24_000`，但 `TaskModeHandler` 仍保留 200K 小窗口时代的 `EVICTION_MAX_RESULT_CHARS = 12_000`（预览 `4_000`）。
   - 结果 `Turn #210` 并行抓回 15K/20K/24K 三章正文后立刻全被驱逐成 4K 残片，反向迫使模型回沙箱 `curl` 重复下载。
5. **基础镜像与宿主机环境硬伤（已在 `v0.10.4` 修复镜像部分）**
   - 旧版 `builder-image/Dockerfile` 缺国内 PyPI 镜像（`PIP_INDEX_URL`）、`/opt/venv` 属主为 `root`（容器运行用户为非 root `agent`）导致装包权限报错、未锁 `pymupdf<2` 导致 `pymupdf 2.3` 强拉 `onnxruntime` + `pymupdf-layout` 触发 180s/240s 连续超时；
   - 生产 ECS（3.6G / 0 Swap）运行本地 `provider=docker` 叠加多进程 Chromium 导致 `kswapd0` 飙升 26.7%、Load 31.38、`HikariPool 47s` 线程假死进而崩服。

---

## 二、参考的官方最佳实践与资料来源

本次架构设计与参数选型直接参考并交叉验证了以下一线工程实践：

1. **DeepSeek Harness (`dsh`) — PTC / Code Mode 官方设计**
   - 来源：DeepSeek 开源 Agent 运行时 `dsh`（`@deepseek-ai/dsh-tool-registry-ptc`、`@deepseek-ai/dsh-ptc-runtime`、`@deepseek-ai/dsh-code-runtime-worker-thread`）
   - 核心启发：
     - 区分 **Standard Mode**（平铺原子工具）与 **PTC / Code Mode**（提供 `run_code` 执行异步 TypeScript 函数体，并在 System Prompt 中注入精准的 **`.d.ts` SDK 声明 `tools.<name>(args)`**）；
     - **阶段化小脚本**（Phase 1 探测抓取落盘 → Phase 2 核心生成 → Phase 3 综合验收），避免 500 行大单体（因 PTC 无事务回滚，高风险调用需 `try/catch`）；
     - **中间数据留在沙箱内存/磁盘**，仅 `return` 精简结构化 JSON 摘要进入上下文，典型可省 80%~90% Token。
2. **Anthropic Engineering — Programmatic Tool Calling (PTC) 与 Prompt Caching**
   - 来源：Anthropic 官方文档（Programmatic Tool Calling / Prompt Caching）及 Claude Code 工程实践
   - 核心启发：
     - **混合共存模式**：支持单步任务走原生工具、多步批量/循环/过滤走代码编排；
     - **Append-Only `<system-reminder>` 尾注**：绝不改写 System Prompt 或历史消息，运行时动态提醒只在里程碑轮次**一次性写入最新一条 `ToolResult` 末尾**，后续永不删除或修改，保证 97%+ 前缀 KV-Cache 命中率；
     - **1M 窗口单条结果溢写线**：Claude Code 常规工具输出单条溢写上限约 `50,000` 字符（大文件读单独自限），而非 12K。
3. **Manus — Context Engineering for AI Agents**
   - 来源：Manus 官方技术博客 *Context Engineering for AI Agents: Lessons from Building Manus*（`manus.im`）
   - 核心启发：
     - **KV-Cache 命中率是 Agent 成本与延迟的第一核心指标**（缓存命中读取在 DeepSeek / 平台侧享 `0.2x` 甚至更低折算）；
     - **顶部字节级静态不变 + "Mask, don't remove"**：严禁在 System Prompt 顶部注入动态步数/时间戳，严禁在运行中途增删 `tools` 列表；
     - **出生即文件外置驱逐（Write-Once Offloading）**：大结果在首次落入上下文前一次性落盘替换为「预览 + 文件路径指针」，之后永不二次裁剪历史（既防 Context Rot，又保持 Append-Only 前缀不变）。
4. **Claude Code / OpenAI Codex — 硬上限与软收敛解耦原则**
   - 核心启发：`maxIters` 应作为宽松的**防死循环硬安全阀**（留足大型工程任务空间），不应压得过小导致任务做到 85% 被粗暴腰斩；效率与收敛由**绝对步数软提醒 + 碎命令纠偏 + 死循环熔断**共同承担。

---

## 三、关键架构权衡（Why We Chose This）

| 决策项 | 备选方案 | 最终方案（`v0.10.5`） | 权衡依据 |
|---|---|---|---|
| **PTC 工具暴露方式** | A. 全折叠（隐藏全部 7 个沙箱原子工具，仅留 `run_code`）<br>B. 共存（保留原子工具 + 新增 `run_code`） | **选 B（共存，直接默认开启，不加多余开关）** | ① 零破坏现有 Vue 可视化点选编辑（`read_file`/`edit_file`/`stage_web_preview`）与 343 条既有测试；② 单步小改动直接调原子工具更轻快；③ 通过 Schema 主次定位 + 连续 3 次 `<1.5s` `execute` 纠偏尾注，防止 DeepSeek 退回碎 Shell 习惯。 |
| **`run_code` 执行位置** | A. 沙箱内代码反连宿主机 RPC 调 `web_fetch` 等<br>B. 沙箱内原生 Node 20 运行时（零反连） | **选 B（沙箱内 Node 20 + `esbuild` TS 剥离，自带 `/tmp` 懒降级）** | 生产同时支持本地 Docker 与阿里云 AgentRun（远端 FC 3.0 无法反连 ECS 内网）。沙箱内 Node 20 直接提供 `tools.sh / readFile / writeFiles / editFile / glob / grep / fetch / html2pdf`，零跨网风险、双引擎行为 100% 一致，且老镜像可自动懒注入 `/tmp/.epsilon-ptc/` 立即可用。 |
| **HTML/网页转 PDF** | 继续靠模型每次现场手写 `cdp.py` + `websocket-client` | **内置无外部依赖的 `html2pdf` CLI（`/usr/local/bin/html2pdf`）与 `tools.html2pdf(...)`** | 纯 Node 20 RFC 6455 客户端实现（0 第三方依赖），自动复用 AgentRun CDP `9222` 或自启本地 Chromium（带 `--no-sandbox --disable-dev-shm-usage`），自动强制懒加载图片 `eager` + 等待字体就绪 + `preferCSSPageSize: true` 支持 `@page` A4/横竖混排，把 10~20 步压成 1 行调用。 |
| **`maxIters` 硬上限** | 压缩为 `40` | **保持 `80` 不变 + 第 20 / 35 / 65 步 Append-Only 软收敛里程碑** | `40` 会误伤大型多页面工程任务；保持 `80` 作安全阀，用固定绝对步数尾注让普通任务在 12~25 步主动收尾，复杂任务也能完整交付。 |
| **单条结果驱逐阈值** | `12_000`（旧）或 `32_000`（偏保守） | **`EVICTION_MAX_RESULT_CHARS = 50_000`，`EVICTION_PREVIEW_CHARS = 8_000`** | 2× 覆盖 `WebFetchAgentTool` 满额 `24_000` 字符（消除自相矛盾）；占 1M 上下文窗口 `<2%`；仍能拦住 100KB~MB 压缩 HTML / 失控日志防 Context Rot。 |

---

## 四、已落地的工程改造清单（`v0.10.4` ~ `v0.10.5`）

1. **沙箱运行时与镜像基础（`v0.10.4` + `v0.10.5`）**
   - [builder-image/Dockerfile](file:///d:/java_IdeaProjects/web-agent/builder-image/Dockerfile) & [deploy/agentrun/Dockerfile](file:///d:/java_IdeaProjects/web-agent/deploy/agentrun/Dockerfile)：
     - 全局配置阿里云 PyPI 源（`PIP_INDEX_URL`、`PIP_TRUSTED_HOST`）；
     - 预装 `beautifulsoup4`、`lxml`、`python-pptx`、`requests` 并锁定 `"pymupdf<2"`（`1.27.2` 零额外依赖，避开 `2.x` 拉入 `onnxruntime`）；
     - Docker 将 `/opt/venv` 授权给 `agent:agent`（消除非 root 装包权限报错）；
     - 全局安装 `esbuild`（Node 20 毫秒级 TS 去类型）并预置 `/usr/local/bin/html2pdf` 与 `/usr/local/lib/epsilon-ptc/runner.mjs`。
2. **真 PTC 工具 `run_code` + 无依赖 `html2pdf` 引擎（`v0.10.5`）**
   - [RunCodeTool.java](file:///d:/java_IdeaProjects/web-agent/src/main/java/com/mcc/webagent/agent/tool/RunCodeTool.java)：向 Task 模式直接注册 `run_code(code, timeoutSeconds?)`，通过随机边界 Heredoc 安全投递脚本（无转义坑），自动优先复用镜像预装运行时并在老镜像下懒注入 `/tmp/.epsilon-ptc/`；
   - `src/main/resources/sandbox/html2pdf.mjs` & `src/main/resources/sandbox/ptc-runner.mjs`（同步内置于双 Dockerfile）：提供零依赖 CDP `Page.printToPDF` 与安全工作区受限的 `tools.*` SDK；
   - [blocks.ts](file:///d:/java_IdeaProjects/web-agent/frontend/src/utils/blocks.ts)：为 `run_code` 补充前端执行链中文展示标签（`运行编排脚本`）。
3. **KV-Cache 零破坏的预算收敛与反碎命令守卫（`v0.10.5`）**
   - [TaskBudgetGuardMiddleware.java](file:///d:/java_IdeaProjects/web-agent/src/main/java/com/mcc/webagent/agent/middleware/TaskBudgetGuardMiddleware.java)：
     - 追踪每轮工具迭代步数与连续 `<1.5s` `execute` 碎命令连击；
     - 在命中里程碑（第 20 / 35 / 65 步）或连续 3 次碎 `execute` 时，参照 `ToolResultEvictionMiddleware` 机制，**仅在最新一条 `ToolResult` 首次发给 LLM 前一次性追加 `<system-reminder>` 并同步写入 `AgentState.contextMutable()`**，后续轮次绝不改写或删除，100% 保护前缀 KV-Cache。
4. **提示词、环境卡片与上下文阈值对齐（`v0.10.5`）**
   - [AgentPromptConstant.java](file:///d:/java_IdeaProjects/web-agent/src/main/java/com/mcc/webagent/common/constant/AgentPromptConstant.java)：在 `TASK_SYSTEM_PROMPT` 注入精准的 `tools` TypeScript `.d.ts` SDK 声明与阶段化 `run_code` 规范；
   - [DockerSandboxStrategy.java](file:///d:/java_IdeaProjects/web-agent/src/main/java/com/mcc/webagent/strategy/sandbox/DockerSandboxStrategy.java) & [AgentRunSandboxStrategy.java](file:///d:/java_IdeaProjects/web-agent/src/main/java/com/mcc/webagent/strategy/sandbox/AgentRunSandboxStrategy.java)：环境卡片写明 `html2pdf` CLI 与 `run_code` 内置能力；
   - [TaskModeHandler.java](file:///d:/java_IdeaProjects/web-agent/src/main/java/com/mcc/webagent/agent/mode/TaskModeHandler.java)：`EVICTION_MAX_RESULT_CHARS = 50_000`、`EVICTION_PREVIEW_CHARS = 8_000`，挂载 `RunCodeTool` 与 `TaskBudgetGuardMiddleware`。

---

## 五、给后续 AI / 开发者的演进红线与待办参考

### 绝对红线（禁止回退）
1. **禁止破坏前缀 KV-Cache**：不要把动态步数、时间戳、请求 ID 写入 System Prompt；不要在任务中途增删 `tools` 数组；不要在 `onReasoning` 里每轮滑动改写或删除历史消息中的 `<system-reminder>`。
2. **禁止放开 `pymupdf` 主版本上限**：`pymupdf>=2` 强制依赖 `onnxruntime` 等重型包，任何 Dockerfile 修改必须保留 `"pymupdf<2"` 并保留国内 PyPI 源。
3. **禁止在低配 ECS（≤4G / 0 Swap）高并发跑本地 Docker + Chromium**：生产推荐切回 `WEBAGENT_SANDBOX_PROVIDER=agentrun`（卸载到阿里云 FC 3.0 MicroVM），或在 ECS 增加 Swap 并把 `docker` 并发限制为 `1`。
4. **路径与安全边界**：`ptc-runner.mjs` 内的 `tools.writeFiles` / `tools.editFile` / `tools.fetch(saveTo)` / `tools.html2pdf` 必须与 `BatchWriteFilesTool` 保持一致的相对路径、防穿越、禁写 `.skills-cache/`、`uploads/`、`.env*` 守卫。

### 后续可继续探索的优化方向
- **线上效果观测指标**：上线 `v0.10.5` 后，重点观察同一 4–6 章 PDF 任务在 `deepseek-v4.1-flash-1214` 下的三项指标：
  1. `run_code` 占比 vs `execute` 碎调用占比（目标：`tool_call_log` 总次数从 40~81 次压至 **≤ 15~20 次**）；
  2. 端到端耗时（目标：从 16~17 分钟压至 **2~5 分钟**）；
  3. Prompt Cache 命中率（目标：维持 **≥ 90%~97%**，验证尾注零缓存损耗）。
- **模型路由与成本细化**：若后续有大量重文档编排任务，可在后台对比 `deepseek-v4.1-flash`（开 PTC）与 `qwen4-max` 的单位任务折算配额与交付质量；前端 Token 用量浮窗可考虑补充一行「折算扣减（缓存 0.2×）」，让用户一眼对上配额账本。
- **跨工具宿主机桥接（按需演进）**：仅当未来需要支持严格断网沙箱（`network=none`）且在 `run_code` 内并发编排大量宿主机 MCP 工具时，再考虑按 Anthropic Pause-and-Resume 协议扩展跨进程工具回呼；当前联网沙箱阶段保持零反连架构最稳健。
