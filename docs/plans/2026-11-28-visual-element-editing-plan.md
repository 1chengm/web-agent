# Visual Element Selection & Targeted Editing Implementation Plan (v2 · 终审定稿版)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 为 `web-agent` 实现覆盖 **WebApp + PPT 双画布** 的「可视化点选元素/块 → 上下文胶囊注入 → AI 精准定向修改」统一体验：
1. 在 `WebAppCanvas`（最新预览版本）开启「选择元素」后，悬停高亮并点选任意 UI 元素（最多 5 个，持久显示 `#1..#5` 编号高亮框），同时捕获「**组件内部 `data-wa-loc` + 父级调用点 `data-wa-owner`**」双层定位链；
2. 在 `PptCanvas` 复用模块一预埋的 `data-wa-block-id` / `data-wa-page-index`，支持直接点选幻灯片内的文本/要点/表格/图表块生成定位胶囊并精准改块；
3. 输入框自动生成可移除定位胶囊并支持一键跳至对应源码行（或定位至 PPT 页块），发送后由服务端安全提取上下文窗口注入 Agent，且 `editLastTurn` 编辑重答自动继承原选中元素。

**Architecture:** 利用 `web-agent` 开发态（Vite 代理 `/sites-preview`）与生产态（Nginx 同源）严格同源的优势，采纳「**构建期双层 Vue SFC AST 标注（原生标签 `data-wa-loc` + 组件调用点 `data-wa-owner`）+ 老站点沙箱启动自动补装升级 + 宿主同源 Iframe 检查器（含 `#1..#5` 多选持久编号框）+ PPT 画布块级点选 + 服务端安全源码窗口提取 + `editLastTurn` 胶囊继承**」统一架构。

**Tech Stack:** Vite 6 + `vue/compiler-sfc`（Builder 模板 AST 双层标注插件） · Vue 3 + TypeScript + Pinia + Tailwind CSS v4 · Java 21 · Spring Boot 4.1.1 · MyBatis-Plus 3.5.17 · AgentScope 2.0.5（`WebAppModeHandler` / `WebBuilderServiceImpl` / `PptModeHandler`） · PostgreSQL JSONB（复用 `chat_message.blocks`，**零数据库表结构变更**）

---

## 一、调研与技术选型（含 v2 全部 5 项终审加固）

### 1. 主流可视化点击定向修改方案对比

| 维度 | 方案 1：纯运行时 DOM 启发式抓取 | 方案 2：DevTools / Vue 运行时 Fiber Hook | **方案 3（选中）：构建期双层 Vue SFC AST 标注 + 宿主同源检查器 + 双画布统一抽象** |
|---|---|---|---|
| **静态生产产物 (`dist/`) 兼容性** | 高（历史版本直接可用） | **不可用**（强依赖 Dev Server） | **极高**：`vite build` 编译期静态注入；自定义配置老站点自动回退语义指纹 |
| **自定义组件与 `v-for` 定位精度** | 较低（易误改复用组件） | 中（仅开发态） | **极高**：原生标签 `data-wa-loc` + 自定义组件调用点 `data-wa-owner` 双层定位链，避免 Vue 3 单根 fallthrough 同名覆盖；Builder Prompt 补充 `v-for` 结合 `textSnippet` 查 `<script setup>` 数据源 |
| **正式发布站点 (`/sites/`) 影响** | 零侵入 | N/A | **零运行时 JS 污染**：检查器完全运行在宿主 SPA，不拆两套 `dist`（轻量只读属性零安全风险） |
| **跨画布扩展性（WebApp + PPT）** | 仅 DOM | 强绑定单框架 | **一套抽象同时服务 `WebAppCanvas`（`web_element`）与 `PptCanvas`（`ppt_block`）** |

### 2. v2 终审定稿的 5 项核心加固

1. **双层组件链定位 + `v-for` 数据源指引**：
   - `vite-plugin-wa-source-tagger.ts` 对原生 HTML 元素（`tagType === 0`）注入 `data-wa-loc="src/...:line:col"`，对自定义 Vue 组件调用点（`tagType === 1`）注入 `data-wa-owner="src/...:line:col"`，利用不同属性名彻底规避 Vue 3 单根组件 attribute fallthrough 互相覆盖；
   - 检查器从被点击节点向上遍历 DOM，收集最近 1 层 `data-wa-loc`（组件内部源码位置）与最近 1 层 `data-wa-owner`（父页面调用点位置），形成「组件内部 + 父调用点」完整定位链；
   - `WebBuilderServiceImpl` System Prompt 明确规则：遇到公共组件时先判别应改调用点传参还是改组件内部；遇到 `v-for` 列表项时结合 `textSnippet` 检索同一组件 `<script setup>` 或父组件的数据源数组。
2. **老站点沙箱平滑自动升级**：
   - `VueTemplateInitializer.java` 每次准备 `/workspace` 时，不仅处理新工作区拷贝，还会检测已有工作区是否缺少 `/workspace/vite-plugin-wa-source-tagger.ts`：若缺失则自动从 `/opt/vue-starter/vite-plugin-wa-source-tagger.ts` 补拷，且**仅当 `/workspace/vite.config.ts` 严格匹配标准 `plugins: [vue()]` 时幂等接入 `waSourceTaggerPlugin()`**；若用户/AI 已深度定制 `vite.config.ts`，则保持不动，运行时优雅回退为语义 DOM 指纹定位。
3. **版本防漂移 & `editLastTurn` 胶囊自动继承**：
   - `WebAppCanvas.vue` 仅在当前预览版本等于该站点**最新有效构建版本**时启用「选择元素」按钮；用户切换到历史旧版本（如 v1 而最新为 v3）时，按钮置灰并提示「请切回最新版以点选修改」，杜绝读旧版行号喂给新版沙箱的漂移错位；
   - `TurnServiceImpl#editLastTurn` 在回滚并重新提交最后一条用户消息前，自动从被编辑 `lastUserMsg.getBlocks()` 中提取原有的 `selection` 块并还原为 `List<VisualSelectionDTO>` 透传至新一轮 `launchTurn`，确保编辑重答不丢失已选定位上下文。
4. **检查器多选交互打磨（`#1..#5` 持久编号框 + 动态重算）**：
   - `previewInspector.ts` 除鼠标悬停高亮框与浮标外，为 `selectionStore` 中已选中的 1–5 个元素在同源 iframe 覆盖层渲染持久的编号高亮框（`#1`..`#5`），并监听 `scroll`（capture）、`resize`、`hashchange` 与 `MutationObserver` 自动重算矩形位置或清理已卸载节点的高亮框。
5. **WebApp + PPT 双画布点选统一闭环**：
   - 模块一已在 `PptSlideRenderer.vue` 为每个 Block 容器预埋 `data-wa-block-id` 与 `data-wa-page-index`；
   - 模块二同步在 `PptCanvas.vue` 工具栏提供「点选改块」开关：点击任意幻灯片 Block 生成 `kind = "ppt_block"` 胶囊（显示「第 N 页 · 块类型 · 文本摘录」）加入同一 `useSelectionStore` 与 `Composer.vue`，提交后由 `PptModeHandler` 将 `<selected_ppt_blocks>` 注入主 Agent，引导精准调用 `edit_ppt_slide` 修改指定页与指定 Block。

---

## 二、完整文件结构映射（File Structure Map）

### Builder 模板与沙箱初始化

| 操作 | 精确文件路径 | 职责 |
|---|---|---|
| Create | `builder-image/template/vite-plugin-wa-source-tagger.ts` | 构建期 Vue SFC AST 双层标注插件（原生 HTML → `data-wa-loc`，自定义组件调用点 → `data-wa-owner`） |
| Modify | `builder-image/template/vite.config.ts` | 注册 `waSourceTaggerPlugin()`（位于 `vue()` 之前） |
| Modify | `src/main/java/com/mcc/webagent/agent/builder/VueTemplateInitializer.java` | 老站点增量自动升级：缺失插件文件时补拷，且仅匹配标准 `plugins: [vue()]` 时幂等接入 |
| Modify | `src/main/java/com/mcc/webagent/agent/builder/VueScaffoldGuide.java` | 说明内置 `waSourceTaggerPlugin()` 禁止移除 |

### 后端新增与修改

| 操作 | 精确文件路径 | 职责 |
|---|---|---|
| Modify | `src/main/java/com/mcc/webagent/common/enums/MessageBlockTypeEnum.java` | 新增 `SELECTION("selection")` 块类型 |
| Create | `src/main/java/com/mcc/webagent/model/dto/VisualSelectionDTO.java` | 统一双画布选中目标 DTO（`web_element` 含 `filePath/line/column` + `ownerFilePath/ownerLine/ownerColumn`；`ppt_block` 含 `deckId/pageIndex/blockId/blockType`） |
| Modify | `src/main/java/com/mcc/webagent/model/request/SubmitTurnRequest.java` | 新增可选 `List<VisualSelectionDTO> selections`（上限 5 项） |
| Create | `src/main/java/com/mcc/webagent/manager/VisualSelectionContextManager.java` | 清洗校验 `selections`、经 `SiteCodeService` 安全读取目标文件与父调用点 `±15` 行源码窗口、构建 `<selected_elements>` / `<selected_ppt_blocks>`、支持 `toMessageBlocks` 与 `fromMessageBlocks`（供 `editLastTurn` 继承） |
| Modify | `src/main/java/com/mcc/webagent/manager/TurnPersistenceManager.java` | `saveUserMessageAndTouchConversation` 写入精简 `selection` 消息块 |
| Modify | `src/main/java/com/mcc/webagent/agent/mode/TurnExecutionContext.java` | 新增 `List<VisualSelectionDTO> selections` |
| Modify | `src/main/java/com/mcc/webagent/service/impl/TurnServiceImpl.java` | `submitTurn` 透传 `selections`；`editLastTurn` 自动从 `lastUserMsg.getBlocks()` 提取并继承原 `selections` |
| Modify | `src/main/java/com/mcc/webagent/agent/builder/TurnBuildContext.java` | 新增 `String selectedElementsContext` |
| Modify | `src/main/java/com/mcc/webagent/agent/mode/WebAppModeHandler.java` | 注入 `<selected_elements>` 至主 Agent 与 `TurnBuildContext` |
| Modify | `src/main/java/com/mcc/webagent/agent/builder/impl/WebBuilderServiceImpl.java` | 将 `selectedElementsContext` 拼入 Builder 任务输入，Prompt 明确双层组件链决策与 `v-for` 结合 `textSnippet` 查 `<script setup>` 数据源规则 |
| Modify | `src/main/java/com/mcc/webagent/agent/mode/PptModeHandler.java` | 注入 `<selected_ppt_blocks>` 引导主 Agent 精准调用 `edit_ppt_slide` 定向改块 |

### 前端新增与修改

| 操作 | 精确文件路径 | 职责 |
|---|---|---|
| Create | `frontend/src/types/selection.ts` | `VisualSelectionTarget`、`WebElementSelection`（含 `ownerFilePath/ownerLine`）、`PptBlockSelection` |
| Create | `frontend/src/stores/selection.ts` | `useSelectionStore`（`inspectMode`、最多 5 项去重、增删清空、会话切换自动重置） |
| Create | `frontend/src/utils/previewInspector.ts` | 同源 iframe DOM 检查器（hover 高亮 + `#1..#5` 持久编号框 + `scroll/resize/hashchange` 跟随重算 + 双层 `data-wa-loc` & `data-wa-owner` 提取 + 语义回退） |
| Modify | `frontend/src/stores/site.ts` | 新增 `isViewingLatestVersion` 计算属性、`highlightedLine` 与 `jumpToSourceLocation(filePath, line?)` |
| Modify | `frontend/src/components/WebAppCanvas.vue` | 预览工具栏新增「选择元素」按钮（仅最新版可用，历史版本置灰提示切回最新版）并同步已选编号框 |
| Modify | `frontend/src/components/CodeViewer.vue` | 逐行高亮目标行并平滑滚动居中 |
| Modify | `frontend/src/components/ppt/PptCanvas.vue` & `PptSlideRenderer.vue` | 新增「点选改块」模式开关，点击带 `data-wa-block-id` 的块渲染编号框并加入 `useSelectionStore` |
| Modify | `frontend/src/components/Composer.vue` | 输入框上方渲染可移除双画布定位胶囊条（点击跳源码行或对应 PPT 页），提交附带 `selections` |
| Modify | `frontend/src/types/message.ts` & `frontend/src/components/ChatStream.vue` | 用户消息气泡渲染紧凑只读 `selection` 定位胶囊 |
| Modify | `frontend/src/api/turn.ts` & `frontend/src/stores/{turn,conversation}.ts` | `submitTurn` 透传 `selections`；切换会话/新建草稿清空 `useSelectionStore` |

---

## 三、分步 TDD 实施计划（Bite-Sized Tasks）

### Task 1: 构建期双层 AST 标注插件 + 老站点沙箱自动升级 (`VueTemplateInitializer`)

**Files:**
- Create: `builder-image/template/vite-plugin-wa-source-tagger.ts`
- Modify: `builder-image/template/vite.config.ts`
- Modify: `src/main/java/com/mcc/webagent/agent/builder/VueTemplateInitializer.java`
- Modify: `src/main/java/com/mcc/webagent/agent/builder/VueScaffoldGuide.java`
- Test: `frontend/tests/waSourceTagger.spec.ts`
- Test: `src/test/java/com/mcc/webagent/agent/builder/VueTemplateInitializerTest.java`

- [ ] **Step 1: 编写双层 AST 标注与老站点补装单测**
  - 验证原生元素（`tagType === 0`）注入 `data-wa-loc`，自定义组件调用点（`tagType === 1`，如 `<PricingCard />`）注入 `data-wa-owner`，跳过 `<template>`/`<slot>`/`<component>`/`<transition>`；
  - 验证 `VueTemplateInitializer` 对已有 `/workspace` 且缺插件文件时补拷插件并仅对标准 `plugins: [vue()]` 幂等接入，对自定义 `vite.config.ts` 不做破坏性修改。
- [ ] **Step 2: 实现插件、`vite.config.ts` 与 `VueTemplateInitializer` 自动补装逻辑**
- [ ] **Step 3: 运行前后端对应单测确认 PASS**

---

### Task 2: 统一双画布选择 DTO 与安全源码窗口解析器 (`VisualSelectionContextManager`)

**Files:**
- Modify: `src/main/java/com/mcc/webagent/common/enums/MessageBlockTypeEnum.java`
- Create: `src/main/java/com/mcc/webagent/model/dto/VisualSelectionDTO.java`
- Modify: `src/main/java/com/mcc/webagent/model/request/SubmitTurnRequest.java`
- Create: `src/main/java/com/mcc/webagent/manager/VisualSelectionContextManager.java`
- Test: `src/test/java/com/mcc/webagent/manager/VisualSelectionContextManagerTest.java`

- [ ] **Step 1: 编写单测覆盖双层文件窗口读取（`filePath` + `ownerFilePath`）、路径越权/跨站静默降级、PPT 块上下文格式化以及 `toMessageBlocks` ↔ `fromMessageBlocks` 无损往返**
- [ ] **Step 2: 实现 `VisualSelectionDTO`、`MessageBlockTypeEnum.SELECTION` 与 `VisualSelectionContextManager`**
- [ ] **Step 3: 运行单测确认 PASS**

---

### Task 3: `TurnServiceImpl`（含 `editLastTurn` 继承）、`WebAppModeHandler`、`WebBuilderServiceImpl` 与 `PptModeHandler` 精准注入

**Files:**
- Modify: `src/main/java/com/mcc/webagent/manager/TurnPersistenceManager.java`
- Modify: `src/main/java/com/mcc/webagent/agent/mode/TurnExecutionContext.java`
- Modify: `src/main/java/com/mcc/webagent/service/impl/TurnServiceImpl.java`
- Modify: `src/main/java/com/mcc/webagent/agent/builder/TurnBuildContext.java`
- Modify: `src/main/java/com/mcc/webagent/agent/mode/WebAppModeHandler.java`
- Modify: `src/main/java/com/mcc/webagent/agent/builder/impl/WebBuilderServiceImpl.java`
- Modify: `src/main/java/com/mcc/webagent/agent/mode/PptModeHandler.java`
- Test: `src/test/java/com/mcc/webagent/agent/mode/VisualSelectionInjectionTest.java`

- [ ] **Step 1: 编写全链路注入单测（`submitTurn` 落 `selection` 块、`editLastTurn` 继承原 `selections`、`WebBuilderServiceImpl` 收到双层源码窗口与 `v-for` 规则、`PptModeHandler` 收到 `<selected_ppt_blocks>`）**
- [ ] **Step 2: 实施服务端接线与 Prompt 强化**
- [ ] **Step 3: 运行 `.\mvnw.cmd -o test` 确认全量 PASS**

---

### Task 4: 前端统一选择 Store (`useSelectionStore`) 与多选编号检查器 (`previewInspector.ts`)

**Files:**
- Create: `frontend/src/types/selection.ts`
- Create: `frontend/src/stores/selection.ts`
- Create: `frontend/src/utils/previewInspector.ts`
- Test: `frontend/tests/previewInspector.spec.ts`
- Test: `frontend/tests/selectionStore.spec.ts`

- [ ] **Step 1: 编写单测覆盖双层 `data-wa-loc` + `data-wa-owner` 采集、语义指纹回退、`#1..#5` 持久编号高亮框同步、`scroll`/`resize`/`hashchange` 位置重算及卸载清理**
- [ ] **Step 2: 实现 `types/selection.ts`、`stores/selection.ts` 与 `utils/previewInspector.ts`**
- [ ] **Step 3: 运行 Vitest 确认 PASS**

---

### Task 5: 接入 `WebAppCanvas`（仅最新版防漂移）、`CodeViewer`（跳行高亮）与 `PptCanvas`（块级点选）

**Files:**
- Modify: `frontend/src/stores/site.ts`
- Modify: `frontend/src/components/WebAppCanvas.vue`
- Modify: `frontend/src/components/CodeViewer.vue`
- Modify: `frontend/src/components/ppt/PptCanvas.vue`
- Modify: `frontend/src/components/ppt/PptSlideRenderer.vue`
- Test: `frontend/tests/dualCanvasInspector.spec.ts`

- [ ] **Step 1: 编写双画布测试（`WebAppCanvas` 切旧版置灰禁用提示、最新版开启点选与编号框同步、`CodeViewer` 跳行高亮、`PptCanvas` 点击 `data-wa-block-id` 生成 `ppt_block` 胶囊）**
- [ ] **Step 2: 实现双画布检查器集成与 `CodeViewer` 行高亮**
- [ ] **Step 3: 运行 `pnpm run typecheck && pnpm vitest run tests/dualCanvasInspector.spec.ts` 确认 PASS**

---

### Task 6: `Composer.vue` 胶囊条、`ChatStream.vue` 只读胶囊与全栈回归

**Files:**
- Modify: `frontend/src/types/message.ts`
- Modify: `frontend/src/api/turn.ts`
- Modify: `frontend/src/stores/turn.ts`
- Modify: `frontend/src/stores/conversation.ts`
- Modify: `frontend/src/components/Composer.vue`
- Modify: `frontend/src/components/ChatStream.vue`
- Test: `frontend/tests/components.spec.ts`
- Test: `frontend/tests/conversationStore.spec.ts`

- [ ] **Step 1: 补充 Composer 胶囊渲染/移除/跳转、ChatStream 历史胶囊渲染与会话切换清空用例**
- [ ] **Step 2: 贯通提交与状态清理，运行全量后端与前端回归测试与构建**

---

### Task 7: 重建 `webagent/builder:node20` 镜像与 6 项端到端验收

- [ ] **Step 1: 执行 `docker build -t webagent/builder:node20 ./builder-image`**
- [ ] **Step 2: 验收 6 项核心场景**：① 新站双层组件链定位；② 老站点下次改稿自动补装插件；③ 查看历史旧版按钮置灰防漂移；④ 多选 `#1..#5` 编号框随滚动重算；⑤ `editLastTurn` 继承原胶囊重答；⑥ PPT 画布点选具体 Block 精准改块。
