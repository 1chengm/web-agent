# Epsilon（`web-agent`）Chat 模式交互式 UI（Interactive / Generative UI）技术调研与路线 B 选型落地报告

> **调研与落盘日期**：2026-12-26（对应发布版本 `v0.10.6`）  
> **目标落点**：在 `web-agent` 现有轻量、无容器沙箱的 [`ChatModeHandler.java`](../../src/main/java/com/mcc/webagent/agent/mode/ChatModeHandler.java)（Web 端普通对话模式）中引入**交互式 UI（Interactive / Generative UI）**能力。  
> **关联文档**：
> - 安全架构与跨源隔离专题：[2026-12-26-sandbox-isolation-security-and-interactive-ui.md](../性能优化/2026-12-26-sandbox-isolation-security-and-interactive-ui.md)
> - 实施计划与减法记录：[2026-12-26-sandbox-isolation-and-chat-interactive-ui-plan.md](../plans/2026-12-26-sandbox-isolation-and-chat-interactive-ui-plan.md)

---

## 一、现状锚定：`web-agent` 架构约束与优势

在对比业界方案前，先锚定项目自身的技术栈与演进边界（详见 [agent-architecture.md](../agent-architecture.md)）：

| 维度 | 当前实态 | 对 `chat` 交互式 UI 选型的硬约束 / 优势 |
| :--- | :--- | :--- |
| **后端与 Agent 引擎** | Java 21 + Spring Boot 4.1.1 + **[AgentScope Java](https://github.com/agentscope-ai/agentscope-java) 2.0.5**（[`pom.xml`](../../pom.xml)） | 后端并非 Node/Next.js，**无法直接运行 React Server Components 或 Vercel AI SDK 服务端流式组件**；但 AgentScope 原生提供 `Toolkit`、`RuntimeContext` 与 `ToolCallDeltaEvent`（[`TurnTelemetryProjection.java`](../../src/main/java/com/mcc/webagent/agent/telemetry/TurnTelemetryProjection.java)），具备工具调用与未来增量流式扩展基础。 |
| **前端技术栈** | **Vue 3.5 + Pinia 4 + Tailwind CSS v4 + TypeScript**（[`frontend/package.json`](../../frontend/package.json)） | **纯 Vue 3 技术栈、零 React**。强绑定 React 的生态（`CopilotKit React`、`Tambo AI`、`@ant-design/x` React 等）无法原生接入。 |
| **`ChatModeHandler` 定位** | 物理剥离文件系统/Shell/动态技能、**零 Docker 容器**、不展开右侧画布；同时服务 Web（`web` / `web-ephemeral`）与 IM 纯文本渠道（`im-dm` / `im-group`）（[`ChatModeHandler.java`](../../src/main/java/com/mcc/webagent/agent/mode/ChatModeHandler.java)） | 1. 交互式 UI 必须**零容器开销、秒级响应**；<br>2. 必须按 `profileKey` 严格隔离渠道——仅 Web 端挂载交互组件工具，绝不污染飞书/QQ 渠道提示词与输出。 |
| **SSE 与消息块体系** | 9 帧 SSE 协议（[`SseFramePayloads.java`](../../src/main/java/com/mcc/webagent/agent/event/SseFramePayloads.java) / [`sse.ts`](../../frontend/src/types/sse.ts)）+ Redis Stream 断线续传 + `chat_message.blocks` JSONB 持久化（[`MessageBlockAccumulator.java`](../../src/main/java/com/mcc/webagent/agent/event/MessageBlockAccumulator.java)） | 渲染端（[`MessageBlockList.vue`](../../frontend/src/components/MessageBlockList.vue)）已是清晰的「结构化块 → 分段渲染器」架构，且 [`MarkdownContent.vue`](../../frontend/src/components/MarkdownContent.vue) 坚持零 `v-html` AST 渲染。 |
| **安全隔离边界** | 主站（`www.epsilon.beauty`）与 `/api/*` 采用 Host-Only HttpOnly Cookie JWT 鉴权 | **硬安全红线**：模型生成的任意 HTML/JS 绝不可在主站同源上下文中执行，必须通过独立无 Cookie 沙箱域（`sandbox.epsilon.beauty`）+ 双层 `iframe sandbox` + 严格 HTTP/Meta CSP 彻底隔离。 |
| **已有模式梯度** | `TaskModeHandler` 负责重型容器构建完整 Vue 3 应用（`WebAppCanvas` + 跨源可视化点选）；`PptModeHandler` 负责 8 类结构化块 + `PptCanvas` | `chat` 交互式 UI 定位为**对话流内联轻量交互原型**，并与既有 `POST /api/chat/conversations/{id}/promote` 形成「Chat 轻原型 → Task 工程化站点」转化漏斗。 |

---

## 二、2025–2026 交互式 AI UI 行业全景调研

当前业界已从「聊天框静态 Markdown」演进为两大正交层面：**传输与安全协议层** + **UI 表达与渲染范式层**。

```mermaid
flowchart LR
    subgraph Transport["1. 传输与隔离协议层 (Transport & Sandbox Protocol)"]
        SSE["HTTP / SSE 增量事件流"]
        AGUI["AG-UI Protocol (事件/状态同步)"]
        MCPApps["MCP Apps / SEP-1865 (ui:// + Sandbox Proxy)"]
    end

    subgraph Spec["2. UI 生成与渲染范式层 (Generation & Rendering)"]
        Controlled["范式一: 预置组件工具调用 (Controlled GenUI)"]
        Declarative["范式二: 声明式组件目录 (A2UI / json-render / OpenUI)"]
        SandboxHTML["范式三: 内联沙箱 HTML/SVG (Claude Interactive Visuals / MiniMax Web)"]
        MiniApp["范式四: 独立前后端微应用 (MiniMax Code MiniApps)"]
    end

    Transport --> Spec
```

### 2.1 主流协议与开源框架横向对比

| 类别 | 代表项目 / 协议 | 官方参考链接 | 核心机制 | Vue 3 支持度 | 与 `web-agent` 契合度简评 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **事件传输协议** | **AG-UI**（Agent-User Interaction Protocol） | [ag-ui-protocol/ag-ui](https://github.com/ag-ui-protocol/ag-ui) | 标准化 SSE 事件流：`TOOL_CALL_START` / `TOOL_CALL_ARGS` / `STATE_SNAPSHOT` / `STATE_DELTA` / `CUSTOM`。 | 框架无关（JS/Python/Go/Kotlin） | 我们已有成熟 9 帧 SSE + Redis Stream 体系，无需整体迁移，但可直接借鉴其流式参数增量思想。 |
| **沙箱 UI 协议** | **MCP Apps（SEP-1865）** | [modelcontextprotocol/ext-apps](https://github.com/modelcontextprotocol/ext-apps) · [MCP 官方文档](https://modelcontextprotocol.io/) | 通过 `ui://` 返回 HTML 模板；Web 宿主必须套一层**独立源 Sandbox Proxy**，以 `postMessage` 双向通信并执行默认拒绝 CSP。 | 框架无关（iframe 渲染） | **双层跨源代理沙箱与通信鉴权模型堪称行业标杆**；我们本次路线 B 直接吸收其安全架构精髓。 |
| **声明式 UI 协议** | **Google A2UI** | [google/A2UI](https://github.com/google/A2UI) · [a2ui.org](https://a2ui.org/) | 模型输出平台无关的声明式 JSON（`createSurface`、`updateComponents`、`updateDataModel`），通过 RFC 6901 JSON Pointer 绑定本地可信组件白名单。 | 官方提供 Lit Web Components / React / Angular / Flutter（Vue 3 需桥接 Custom Element） | 跨端（Web/iOS/Android）标准极强，但纯 Web 场景信封偏重，且无原生 Vue 3 渲染包。 |
| **声明式 UI（Vue 原生）** | **Vercel `json-render`** | [vercel-labs/json-render](https://github.com/vercel-labs/json-render) · [json-render.dev](https://json-render.dev/) | 通过 Zod 定义组件与 Action 目录并生成 System Prompt；模型流式输出 SpecStream（RFC 6902 JSON Patch JSONL），`@json-render/vue` 原生渲染。 | **官方一级支持**（`@json-render/vue`） | 与 Vue 3.5 天然兼容；但 JSONL Patch Token 开销较高，且受预注册组件目录上限约束。 |
| **声明式 UI（Vue 原生 + 省 Token）** | **Thesys OpenUI** | [thesysdev/openui](https://github.com/thesysdev/openui) · [openui.com](https://www.openui.com/) | 用面向行的紧凑 DSL（OpenUI Lang）替代冗长 JSON，内置流式容错解析器；通过 `createLibrary` 注册组件并由 `onAction` 回传交互。 | **官方一级支持**（`@openuidev/vue-lang`） | 公开基准较 JSON 省 **50%–67% Token**；但属于专有小众 DSL，多供应商模型切换下稳定性需持续喂示例，且仍受组件目录约束。 |
| **现成 AI 组件库（Chat / GenUI）** | **React 系**：CopilotKit、assistant-ui、Tambo AI、Ant Design X<br>**Vue 3 系**：Element-Plus-X、ant-design-x-vue | [CopilotKit](https://github.com/CopilotKit/CopilotKit) · [assistant-ui](https://github.com/assistant-ui/assistant-ui) · [tambo-ai/tambo](https://github.com/tambo-ai/tambo) · [ant-design/x](https://github.com/ant-design/x) · [Element-Plus-X](https://github.com/element-plus-x/Element-Plus-X) · [ant-design-x-vue](https://github.com/wzc520pyfm/ant-design-x-vue) | React 系主要打通 Zod 组件注册与流式 Props；Vue 3 社区库偏重 `Bubble` / `Sender` / `Typewriter` 等聊天壳层，通常绑定 Element Plus 或 Ant Design Vue。 | React 系不兼容；Vue 系多带重型设计体系耦合 | 我们已自研高度定制的 Tailwind v4 + `lucide-vue-next` 聊天壳层，不引入外部重型 UI 组件库。 |

### 2.2 标杆产品工程实践深拆

1. **Anthropic Claude（Interactive Visuals & Artifacts）**（参考：[Claude](https://claude.com) · [Claude Help Center](https://support.anthropic.com)）
   - **显式 Tool Call 驱动，而非正则劫持 Markdown 代码块**：通过专用工具把交互组件与自然语言正文结构化分离，消息持久化清晰，不会破坏 Markdown AST 渲染。
   - **宿主主题变量注入**：向沙箱注入宿主语义 CSS 变量（对应本项目 `--wa-*`），让自由生成的 HTML/SVG 组件天然融入主站明暗主题。
   - **双向回传闭环（`sendPrompt` Bridge）**：沙箱内可通过轻桥函数把用户的滑块参数、选项或分析请求打包回传给宿主，触发下一轮对话推理。
   - **Artifacts vs Inline Visuals 分层**：对话流内联轻量交互卡片负责即兴演示与工具计算；独立侧栏 Artifacts 负责长期迭代交付物——这与我们 `Chat`（内联卡片）vs `Task`（右侧 `WebAppCanvas` + 完整 Vue 工程）的产品分层高度一致。

2. **Vercel v0（独立根域沙箱隔离实践）**（参考：[v0.app](https://v0.app) · [Vercel](https://vercel.com)）
   - 将 AI 生成的动态预览全部托管在完全独立于主站（`vercel.com` / `v0.dev`）的无 Cookie 隔离域名（`*.vusercontent.net`）下，配合严格 CSP 与 iframe 隔离，从根源阻断不可信脚本读取主站 Cookie、`localStorage` 或借父窗口调用主站 API。

3. **MiniMax 体系的双路线对照**（参考：[MiniMax-AI/minimax-code](https://github.com/MiniMax-AI/minimax-code) · [MiniMax-AI/MiniMax-Code-MiniApps](https://github.com/MiniMax-AI/MiniMax-Code-MiniApps)）
   - **MiniMax Code MiniApps**：基于 Electron 桌面宿主的插件体系（`miniapp.json` + 独立前端 WebView + 本地 Node 服务 + Host MCP 权限声明），适合重型本地桌面工作台，**不符合我们零容器纯 Web `ChatModeHandler` 的定位**。
   - **MiniMax Agent Web HTML Sandbox**：Web 端由模型单次输出自包含 HTML/CSS/JS，置于 `iframe sandbox="allow-scripts allow-forms"` 中提供「预览 / 源码」切换与 `postMessage` 双向通信——与本项目的轻量内联定位契合。

---

## 三、核心技术路线 PK：路线 A vs 路线 B

排除不适配的方案后，面向 `web-agent` `ChatModeHandler` 的可行路线收敛为两条：
- **路线 A（声明式组件目录流）**：基于 `@openuidev/vue-lang` 或 `@json-render/vue` 的白名单组件渲染；
- **路线 B（内联沙箱 HTML/SVG Widget）**：借鉴 Claude Interactive Visuals + MCP Apps 双层代理沙箱 + Vercel v0 跨源隔离范式。

| 评估维度 | 路线 A：声明式组件目录流（`@json-render/vue` / `@openuidev/vue-lang`） | 路线 B：内联沙箱 HTML/SVG Widget（最终选定方案） |
| :--- | :--- | :--- |
| **表现力与自由度** | **中等（受组件目录上限约束）**：适合 KPI 卡片、表格、表单，无法现场生成算法动画、定制计算器、物理/金融参数模拟器。 | **极高（近乎无限）**：计算器、参数模拟器、算法/原理动态演示、SVG 互动图解均可即兴生成。 |
| **视觉与品牌一致性** | **极高（100% 原生 Vue 组件）** | **中高**：通过宿主注入真实 `--wa-*` CSS 变量与实时明暗主题同步，达到近似原生观感。 |
| **安全隔离机制** | 无任意 JS 执行，天然安全。 | 通过**独立无 Cookie 沙箱域（`sandbox.epsilon.beauty`）+ 双层 `iframe sandbox`（内层无 `allow-same-origin`）+ 严控 HTTP/Meta CSP（`connect-src 'none'; form-action 'none'`）** 达成生产级隔离。 |
| **前后端耦合与维护成本** | **中等偏高**：Java 后端 Prompt 与 Vue 前端组件目录需长期同步维护。 | **极低（一次建设、长期复用）**：后端仅 1 个无状态 `AgentTool`，前端仅 1 套通用沙箱卡片组件与代理页。 |
| **多模型泛化能力** | 依赖模型严格遵循自定义 Schema / 专有 DSL，用户切换多供应商模型时容错压力大。 | 主流大模型（Qwen、DeepSeek、Claude、GPT、Gemini、MiniMax）对 HTML/CSS/SVG/JS 原生熟练度最高。 |
| **与 `TaskModeHandler` 衔接** | 难以直接转为独立网页应用。 | 天然闭环：卡片顶部一键「转到 Task」，将 `title + code` 直接作为上下文升格为可构建发布的 Vue 3 工程。 |

---

## 四、最终决策与业界最佳实践映射（为什么选择路线 B）

结合 `web-agent`（Epsilon）支持多模型供应商切换、纯 Vue 3 前端、Java/AgentScope 后端以及已有 `Task`/`PPT` 重型工作区的产品格局，**最终选定并已落地路线 B（版本 `v0.10.6`）**，并在落地中做了克制、高 ROI 的架构取舍：

### 4.1 选定路线 B 的 4 个核心理由

1. **开放式通用对话表现力无上限**：`chat` 模式面向极度发散的日常提问，路线 B 无需穷举预建组件即可覆盖计算器、对比工具、算法演示、数据可视化等长尾交互需求。
2. **跨模型泛化最稳健**：项目支持 BYOK 多供应商模型切换，标准 HTML/CSS/SVG/JS 在各类模型上的可用率远高于专有 DSL 或复杂 JSON Patch。
3. **研发与长期维护 ROI 最高**：后端零 Docker 容器、零新建数据库表（复用 `chat_message.blocks` JSONB）、零前后端组件目录同步负担。
4. **打通「Chat → Task」产品漏斗**：轻原型秒级出图后，一键复用现有 `POST /api/chat/conversations/{id}/promote` 无缝升格至 Task 模式继续工程化开发与上线。

### 4.2 借鉴业界最佳实践在本项目中的具体落点

| 借鉴的业界最佳实践 | 对应权威文档 / 规范 | 本项目 `v0.10.6` 实际实现文件 |
| :--- | :--- | :--- |
| **显式 Tool Call 驱动 + 按渠道隔离挂载**（参考 Claude `show_widget` / Artifacts 分层） | [Claude](https://claude.com) · [AgentScope Java](https://github.com/agentscope-ai/agentscope-java) | [`RenderInteractiveWidgetTool.java`](../../src/main/java/com/mcc/webagent/agent/tool/RenderInteractiveWidgetTool.java)、[`ChatModeHandler.java`](../../src/main/java/com/mcc/webagent/agent/mode/ChatModeHandler.java)（仅 Web Profile 挂载，IM 渠道物理零挂载） |
| **独立无 Cookie 沙箱域 + 双层代理沙箱**（参考 MCP Apps SEP-1865 Sandbox Proxy 与 Vercel v0 `vusercontent.net`） | [MCP Apps (`ext-apps`)](https://github.com/modelcontextprotocol/ext-apps) · [v0.app](https://v0.app) · [MDN `<iframe>` sandbox](https://developer.mozilla.org/docs/Web/HTML/Element/iframe) | [`nginx-sandbox-ssl.conf.template`](../../frontend/nginx-sandbox-ssl.conf.template)、[`widget-proxy.html`](../../frontend/public/widget-proxy.html)、[`InlineWidgetCard.vue`](../../frontend/src/components/InlineWidgetCard.vue)（外层走 `sandbox.epsilon.beauty/widget-proxy.html`，内层无 `allow-same-origin` 空源；本地开发无域名时自动降级为空源 `srcdoc`） |
| **HTTP/Meta 默认拒绝 CSP + `Origin-Agent-Cluster`**（断绝外网数据外泄与跨源进程干扰） | [MDN CSP](https://developer.mozilla.org/docs/Web/HTTP/Headers/Content-Security-Policy) · [MDN CSP `sandbox`](https://developer.mozilla.org/docs/Web/HTTP/Headers/Content-Security-Policy/sandbox) · [MDN `Origin-Agent-Cluster`](https://developer.mozilla.org/docs/Web/HTTP/Headers/Origin-Agent-Cluster) | [`nginx-sandbox-ssl.conf.template`](../../frontend/nginx-sandbox-ssl.conf.template)、[`nginx-app-locations.inc`](../../frontend/nginx-app-locations.inc)、[`widgetSandbox.ts`](../../frontend/src/utils/widgetSandbox.ts)（锁定 `default-src 'none'; connect-src 'none'; form-action 'none'` 与 `Origin-Agent-Cluster: ?1`） |
| **强校验 `postMessage` 双向通信桥**（`event.origin` + `event.source` + 随机 `token` 三重校验，支持高度自适应、主题同步与 `sendPrompt` 追问） | [MDN `window.postMessage()`](https://developer.mozilla.org/docs/Web/API/Window/postMessage) | [`widgetSandbox.ts`](../../frontend/src/utils/widgetSandbox.ts)（单源构建 `buildWidgetSrcdoc` + `window.waBridge`）、[`InlineWidgetCard.vue`](../../frontend/src/components/InlineWidgetCard.vue) |
| **一期高 ROI 务实裁剪**（聚焦终态秒显，不做复杂半截 DOM `morphdom` 流式修补，保留二期演进接口） | [AG-UI Protocol](https://github.com/ag-ui-protocol/ag-ui) | 复用现有 9 帧 SSE `artifact_update`（`kind = inline_widget`）直接渲染并持久化；如未来大卡片等待耗时成为瓶颈，可再基于 AgentScope `TOOL_CALL_DELTA` 增量演进。 |

---

## 五、参考资料与官方文档索引

### 5.1 交互式 AI UI 协议与框架

- **MCP Apps（SEP-1865）官方仓库与规范**：<https://github.com/modelcontextprotocol/ext-apps>
- **Model Context Protocol 官方文档**：<https://modelcontextprotocol.io/>
- **AG-UI Protocol（Agent-User Interaction Protocol）**：<https://github.com/ag-ui-protocol/ag-ui>
- **Google A2UI（Agent-to-User Interface）**：<https://github.com/google/A2UI> · <https://a2ui.org/>
- **Vercel Labs `json-render`（含 `@json-render/vue`）**：<https://github.com/vercel-labs/json-render> · <https://json-render.dev/>
- **Thesys OpenUI（含 `@openuidev/vue-lang`）**：<https://github.com/thesysdev/openui> · <https://www.openui.com/>
- **AgentScope Java 官方仓库**：<https://github.com/agentscope-ai/agentscope-java>

### 5.2 业界标杆产品与开源 AI 组件生态

- **Anthropic Claude（Interactive Visuals & Artifacts）**：<https://claude.com> · <https://support.anthropic.com>
- **Vercel v0（AI Web 生成与跨源隔离预览）**：<https://v0.app> · <https://vercel.com>
- **MiniMax Code & MiniApps**：<https://github.com/MiniMax-AI/minimax-code> · <https://github.com/MiniMax-AI/MiniMax-Code-MiniApps>
- **CopilotKit**：<https://github.com/CopilotKit/CopilotKit>
- **assistant-ui**：<https://github.com/assistant-ui/assistant-ui>
- **Tambo AI**：<https://github.com/tambo-ai/tambo>
- **Ant Design X & Vue 社区生态**：<https://github.com/ant-design/x> · <https://github.com/wzc520pyfm/ant-design-x-vue> · <https://github.com/element-plus-x/Element-Plus-X>

### 5.3 浏览器沙箱安全与跨源通信标准（MDN Web Docs）

- **`<iframe>` 元素与 `sandbox` 属性规范**：<https://developer.mozilla.org/docs/Web/HTML/Element/iframe>
- **`Content-Security-Policy`（CSP）响应头指南**：<https://developer.mozilla.org/docs/Web/HTTP/Headers/Content-Security-Policy>
- **`Content-Security-Policy: sandbox` 指令**：<https://developer.mozilla.org/docs/Web/HTTP/Headers/Content-Security-Policy/sandbox>
- **`Origin-Agent-Cluster` 进程集群隔离头**：<https://developer.mozilla.org/docs/Web/HTTP/Headers/Origin-Agent-Cluster>
- **`window.postMessage()` 跨源通信安全规范**：<https://developer.mozilla.org/docs/Web/API/Window/postMessage>
