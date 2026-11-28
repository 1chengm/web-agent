# PPT Generation Module Implementation Plan (v3 · 最终定稿版)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在 `web-agent` 中集成基于 AgentScope 2.0.5 的对话式 PPT 生成模块，支持「主题/参考文档附件输入 → 结构化大纲无状态 HITL 确认与可视化编辑 → 正交阶段 DAG 编排与虚拟线程并发逐页增量生成（支持中途暂停/断点续做与单页容错降级） → 画布结构化微调/换主题同步重渲染与对话零失步 → 质检导出原生可编辑 `.pptx` 并归档 MinIO」，全栈零冗余复用现有 MVC 与 Agent 底座。

**Architecture:** 采纳「语义 Block + Flex 布局树几何求解 + 纯 Java Apache POI 5.4.1 原生渲染 + 前后端同源 JSON 渲染（4 类图表采用零依赖纯 SVG 组件）」路线，摒弃 Docker 沙箱跑脚本与重型 HTML-to-PPTX 浏览器截图方案，同时彻底剔除 `ai-ppt-generator` 中冗余的 LangChain4j / LangGraph4j / Redis Pub-Sub / 独立 Worker 栈。通过泛化 `AbstractHarnessModeHandler`（含 `primaryModelSlot()` 与 `executeHarnessRun()` 模板方法）、新增 `PptModeHandler`（每轮执行前自动注入最新 `ppt_deck` 轻量摘要防对话/画布失步）与 4 个实现官方 `AgentTool` 接口的受控领域工具（`generate_ppt_outline` / `generate_ppt_deck` / `edit_ppt_slide` / `switch_ppt_theme`），完整复用 `web-agent` 现有的 AgentScope `DistributedStore`、`SharedUserMemoryStore`、`ModelFactory`、`TurnEventServiceImpl`（Redis Stream）、`ObjectStorageManager`（MinIO）、`ArtifactController` 与前端多态右侧画布。

**Tech Stack:** Java 21 (Virtual Threads) · Spring Boot 4.1.1 (`@Qualifier("jackson2ObjectMapper")`) · MyBatis-Plus 3.5.17 · PostgreSQL (JSONB，手工执行 `docs/schema.sql`，无 Flyway / 无启动期 DDL) · Redis Stream · MinIO · AgentScope 2.0.5 (`HarnessAgent`, `AgentTool`, `ModelFactory`) · Apache POI `poi-ooxml 5.4.1` · Apache PDFBox `3.0.5`（仅文档解析，V1 排版度量零 AWT 依赖） · Vue 3 + TypeScript + Tailwind CSS v4 + Pinia + 纯 SVG 轻量图表

---

## 一、调研与技术选型

### 1. 主流 AI PPT 生成方案横向对比

综合 2025–2026 业界代表项目（Presenton、PPTAgent、Slidev、Playwright + PptxGenJS、`python-pptx`）与 `D:\java_IdeaProjects\ai-ppt-generator` 实践，四类主流技术路线对比如下：

| 维度 | 方案 1：HTML/CSS + Playwright DOM-to-PPTX / 截图（Slidev / Gamma 风格） | 方案 2：Docker 沙箱跑 `python-pptx` / `pptxgenjs` 脚本 | 方案 3：纯母版 `.pptx` 固定占位符槽位填充（Presenton 经典模式） | **方案 4（选中）：语义 Block + Flex 布局树求解 + 纯 Java Apache POI 原生渲染 + 前后端同源渲染** |
|---|---|---|---|---|
| **原生 PPTX 可编辑性** | 截图式不可编辑；DOM-to-XML 映射脆弱，阴影/Flex 折行易漂移 | **高**（原生形状/文本/表格） | **高**（严格遵循企业母版占位符） | **极高**（原生 `XSLFTextBox` / `XSLFTable` / `XDDFChart` / 讲者备注 + `normAutofit` 防溢） |
| **排版自由度与稳定性** | 视觉上限极高，但导出 OOXML 还原度不可控 | LLM 手算 `(x, y, w, h)` 极易重叠或越界 | 高度稳定，但版式死板、难以应对异构信息密度 | **高且可控**：LLM 输出语义块 + 逻辑 Flex 树（`row/col + ratios`），确定性几何求解器算坐标 + 零 AWT 确定性 CJK/Latin 宽度溢出质检 |
| **Web 端实时预览体验** | Web 原生渲染最好，但与导出 PPTX 往往不一致 | 需 LibreOffice 转 PDF/PNG，延迟高、字体漂移、**无法逐页流畅增量预览** | 预览同样需外部转换或额外写前端映射 | **毫秒级逐页流式预览**：后端唯一真源提供 `GET /api/ppt/themes` + 同构 `pptFlexSolver.ts` + 零依赖纯 SVG 4 类图表，**所见即所得** |
| **运行开销与部署复杂度** | 需常驻 Headless Chromium（单实例 300MB–1GB 内存） | 需拉起 Docker 沙箱，与 WebApp 争抢 `UserSandboxLock`，冷启慢 | 轻量，但强依赖人工制作维护大量 `.pptx` 母版 | **零外部进程 / 零 Docker / 零 LibreOffice / 零系统字体依赖**：纯 `eclipse-temurin:21-jre` 稳定运行，Java 21 虚拟线程并发按页生成 |
| **与 `web-agent` 契合度** | 需引入 Node/Playwright 运行时 | 复用沙箱但挤占容器配额、跨进程调试难 | 缺乏灵活对话式局部改稿与布局重组能力 | **100% 契合 Java 21 + AgentScope 2.0.5 + MinIO + Vue 3 栈**，直接吸收 `ai-ppt-generator/java_backend` 验证过的领域内核 |

**选型结论**：选择 **方案 4**。核心优势在于**解耦「AI 内容与结构推理」与「确定性几何排版/OOXML 渲染」**，兼得真正可编辑的原生 `.pptx`、毫秒级前后端同源逐页预览以及零容器/零 Chromium 极简运维。

---

### 2. `ai-ppt-generator` 精华吸收 vs. 冗余剔除清单

| 模块 / 机制 | 在 `ai-ppt-generator` 中的实现 | 在 `web-agent` 中的处理决策 |
|---|---|---|
| **语义 Block + Flex 布局树 + 几何求解器** | `domain/Geometry`, `domain/content/Blocks`, `domain/flex/FlexSolve/FlexFit/FlexWidth/FlexSkin`, `shared/{themes,flex-presets}` | **直接精简吸收**：强类型 `model/dto/` + `PptLayoutSolverManager`；4 套 Theme JSON 仅存于后端 `classpath:ppt/themes/`，前端通过 `GET /api/ppt/themes` 拉取缓存，确保单一数据源 |
| **字体与文本溢出度量** | `TextMetrics` 依赖宿主机 FontBox 字体目录 | **V1 零 AWT 确定性改造**：生产镜像 `Dockerfile` 为极简 `eclipse-temurin:21-jre`（无 `fontconfig`/中文字体），V1 采用**确定性 CJK 宽字符/ASCII 宽度系数表**估算折行溢出 + POI 公开 CTXml `normAutofit` 自动缩字兜底，严禁调用 `java.awt.Font` 或依赖宿主机字体目录 |
| **纯 Java 原生 PPTX 渲染 + 回读验证** | `render/PptxRenderer` + `PptxVerify`（含反射调 POI 内部方法） | **吸收并消除反射隐患**：全量改用 POI 5.4.1 公开 API 与公开 CTXml 对象（`CTTextBodyProperties#addNewNormAutofit()`），保留导出后 `XMLSlideShow` 回读校验 |
| **结构化文档摄取** | `ingest/PdfParser` / `DocxParser` / `MarkdownParser` / `PlainTextParser` | **精简吸收为 `DocumentIngestManager`**：通过 `POST /api/artifacts/upload` 落带 `userId` 归属的 `artifact(kind=upload)`，解析后的 `SourceSection[]` 缓存至 `ppt_deck.source_summary` JSONB 供第 2 轮直接复用 |
| **配图管线** | 百炼文生图 → Unsplash → 矢量占位图 | **DAG `IMAGES` 阶段直通 + 扩展点**：V1 的 `IMAGES` 阶段走主题配色原生矢量占位直通（`VectorPlaceholderImageProvider`）；V2 无缝插拔百炼/Unsplash AI 生图与单图失败补偿捞起，不改状态机 |
| **LangChain4j + LangGraph4j** | `OutlineWorkflow` + `SlideWorkflow` | **彻底剔除**：改用 `web-agent` 现有 **AgentScope 2.0.5**（`HarnessAgent` + `AgentTool` + `ModelFactory`）+ 纯 Java 正交阶段 DAG 流水线与 1 轮自纠循环 |
| **Redis Pub/Sub + 独立 Worker 进程** | `WorkerRunner` + `EventStreamService`（仅快照，无断线续传） | **彻底剔除**：复用 `web-agent` 现有 `TurnServiceImpl` + `TurnEventServiceImpl`（Redis Stream + `Last-Event-ID` 补帧 + 停止中断） |
| **实时按需导出不归档** | `GET /deck/export` 每次同步重渲染 | **升级改进**：单 Deck 维护**单条稳定 `artifact` 行**，生成/画布改页/换主题后渲染上传 `ppt/{uid}/{deckId}/v{rev}.pptx` 并原地更新该 `artifact` 行，下载即最新 |

---

### 3. AgentScope 2.0.5 集成架构与 v3 最终定稿设计

```text
用户消息 / POST /api/artifacts/upload(草稿或会话附件) / 画布大纲确认 / 画布结构化编辑
        │
        ▼
TurnServiceImpl (校验 attachmentIds 归属并回填 artifact.conversation_id)
        │
        ▼
AgentModeRegistry ──► PptModeHandler (extends AbstractHarnessModeHandler)
                          │  • primaryModelSlot() → ModelSlotEnum.PPT（缺失回退 CHAT）
                          │  • 每轮执行前自动注入最新 ppt_deck 轻量摘要（status/stage/theme/页标题与状态）
                          │  • 共享 SharedUserMemoryStore (MEMORY.md) + PG DistributedStore
                          │  • 复用 executeHarnessRun() + AgentEventMapper + BuilderCircuitBreakerMiddleware
                          ▼
                Toolkit (4 个实现官方 AgentTool 接口的受控工具)
      ┌───────────────────┬─────────────────────┬────────────────────┐
      ▼                   ▼                     ▼                    ▼
generate_ppt_outline generate_ppt_deck     edit_ppt_slide      switch_ppt_theme
      │                   │                     │                    │
      └───────────────────┴─────────────────────┴────────────────────┘
                          │
                          ▼
                PptServiceImpl (正交 status + stage 确定性 DAG 流水线)
      ├─ Stage OUTLINE:
      │     DocumentIngestManager (解析 PDF/DOCX/MD/TXT → 缓存至 ppt_deck.source_summary JSONB)
      │     → invokeStructuredModel(PPT) 流式聚合 + 线程安全累加 ChatUsage + PptJsonNormalizer
      │     → upsert ppt_deck(status=OUTLINE_DRAFT, stage=OUTLINE) + 单条稳定 artifact 行 → 推 outline 卡片
      ├─ Stage SLIDES (支持 PAUSED 断点续做，仅生成 PENDING/FAILED 页):
      │     虚拟线程 + Semaphore → 写入 ConcurrentHashMap<pageIndex, PptSlideDTO>
      │     • 每页完成后推增量 SSE: {stage:"slide_ready", readyPages, totalPages, slide}（O(N)）
      │     • 单页校验溢出最多自纠 1 轮，仍失败降级 PptSlideStatusEnum.FALLBACK（安全纯文本/要点布局）
      │     • 响应 stopRequested：保留已完成页落库，置 status=PAUSED 供下次断点续做
      ├─ Stage IMAGES (V1 矢量占位直通；V2 无缝插拔 AI 生图与失败补偿捞起)
      ├─ Stage RENDER:
      │     PptxRenderManager (零 AWT + 无反射 POI 5.4.1 原生渲染 + 回读验证)
      │     → ObjectStorageManager 上传 ppt/{uid}/{deckId}/v{rev}.pptx
      │     → 原地更新该 Deck 唯一 artifact 行 (status=READY, object_key, size_bytes, sha256)
      │     → 更新 ppt_deck(status=READY, stage=RENDER, error_msg=null) → 推轻量终态摘要帧
      └─ 画布直改同步闭环:
            已有 slides 时，POST /api/ppt/{deckId}/slide/update & /theme 同步重渲染上传并原地更新 artifact
```

#### v3 全部 6 项定稿共识（叠加 v2 全部 P0/P1/P2 工程加固）

1. **归档模型 & Fork 唯一键冲突（v3 定稿 #1）**：
   - 单 Deck 维护**单条稳定 `artifact` 行**（`ppt_deck.artifact_id` 永不漂移）；每次全量生成、画布改页、对话改页或换主题渲染时，上传新版本键 `ppt/{uid}/{deckId}/v{rev}.pptx` 至 MinIO，并**原地更新该 `artifact` 行**的 `object_key`、`size_bytes`、`sha256`、`meta`、`status`（历史卡片点击下载永远拿到最新版本）。
   - 同模式 `ppt -> ppt` Fork 时深拷贝 `ppt_deck`（保留 `outline_json`、`slides_json`、`source_summary`、`theme_id`、`status`、`stage`、`error_msg`），若源 Deck 已有 `READY` 产物，则直接调用现有 `ObjectStorageManager#getObject(bucket, srcKey)` + `putObject(bucket, dstKey, ...)` 流式复制到新键 `ppt/{uid}/{newDeckId}/v1.pptx` 并插入新的 `artifact` 行（**零 `ObjectStorageManager` 接口改动**，严格满足 PostgreSQL `unique (bucket, object_key)` 约束）。
2. **DAG 阶段编排 & 断点容错（v3 定稿 #2）**：
   - `ppt_deck` 采用正交双字段 + 错误记录：
     - `status`（`PptDeckStatusEnum`）：`OUTLINE_DRAFT` / `RUNNING` / `PAUSED` / `READY` / `FAILED`；
     - `stage`（`PptStageEnum`）：`OUTLINE` → `SLIDES` → `IMAGES` → `RENDER`；
     - `error_msg`（`text`）：记录整阶段不可恢复异常原因，正常完成或重新进入执行时清空为 `null`。
   - 单页 `PptSlideDTO` 新增 `status`（`PptSlideStatusEnum`：`PENDING` / `READY` / `FALLBACK` / `FAILED`）：
     - **中途停止断点续做**：生成期间若收到 `stopRequested`，已完成的页保留写入 `slides_json`，未完成页保持 `PENDING`，整份 Deck 置为 `status = PAUSED`（保留当前 `stage`）；用户再次触发 `generate_ppt_deck` 时自动跳过已 `READY` 的页，仅续做 `PENDING` / `FAILED` 页。
     - **单页容错降级**：单页 JSON 异常或几何溢出经最多 1 轮 LLM 自纠后若仍失败，**不中断整份 Deck**，降级为安全纯文本/要点布局并将该页标记 `status = FALLBACK`，继续推进 `IMAGES` → `RENDER` 产出可下载 `.pptx`；仅整阶段不可恢复异常（如文档全量解析失败、MinIO 上传失败、POI 渲染崩溃）才置 `status = FAILED` 并记录 `error_msg`。
     - **V1 `IMAGES` 阶段直通**：阶段推进遵循 `OUTLINE → SLIDES → IMAGES → RENDER`，V1 的 `IMAGES` 阶段由 `VectorPlaceholderImageProvider` 零耗时直通，V2 可无缝插入 AI 生图与失败图片补偿重试。
     - **重启孤儿自愈**：`TurnPersistenceManager#reconcileOrphanTurns()` 启动自愈时，同步扫描 `ppt_deck.status = 'RUNNING'` 的孤儿记录：若 `slides_json` 已有非空已生成页则收敛为 `PAUSED`；若仅有 `outline_json` 则收敛为 `OUTLINE_DRAFT`；否则收敛为 `FAILED` 并写入 `error_msg = 'PROCESS_RESTART'`。
3. **参考文档跨轮挂载与缓存（v3 定稿 #3）**：
   - `POST /api/artifacts/upload` 允许先落 `conversation_id = null`（完美兼容「新会话草稿态尚未落 `chat_conversation`」时的提前上传），强制写入 `user_id = currentUserId, kind = 'upload', status = 'READY'` 并返回 `ArtifactUploadVO(artifactId, filename, contentType, sizeBytes, url)`。
   - `TurnServiceImpl#submitTurn` 提交轮次时，若 `request.getAttachmentIds()` 非空，立即校验每条 `artifact` 均属于 `currentUserId && kind == 'upload'`（否则抛 `403`），并把 `conversation_id == null` 的上传产物原地回填为当前 `conversationId`（禁止跨会话盗用已绑定其他会话的附件）。
   - `DocumentIngestManager` 解析出的 `SourceSection[]` 持久化至 `ppt_deck.source_summary` JSONB；第 2 轮 `generate_ppt_deck` 并发填页与后续 `edit_ppt_slide` 直接读库中的 `source_summary`，**不再重复拉 MinIO 或重解析 PDF/DOCX**。
4. **画布直改渲染时机 & Agent 零失步同步（v3 定稿 #4）**：
   - 画布手工修改大纲（`POST /api/ppt/{deckId}/outline/update`）仅更新数据库与 `revision`（大纲态无需渲染 `.pptx`）；
   - 当 Deck 已有 `slides`（非空且非 `OUTLINE_DRAFT`）时，画布单页结构化修改（`POST /api/ppt/{deckId}/slide/update`）与画布换主题（`POST /api/ppt/{deckId}/theme`）接口**同步重渲染 `.pptx`、上传 `ppt/{uid}/{deckId}/v{rev}.pptx` 并原地更新唯一 `artifact` 行**，确保用户点击「下载 `.pptx`」永远与画布所见一致；大纲态换主题则仅改库不渲染。
   - `PptModeHandler#execute()` 每轮执行前自动查询当前会话最新的 `ppt_deck` 轻量摘要（`deckId`、`status`、`stage`、`themeId`、`revision`、各页 `pageIndex` / `title` / `status`），拼装为 `<current_ppt_deck_state>` 动态上下文块注入本轮输入（不落入用户可见消息气泡），保证主 Agent 始终感知用户在画布上的手工编辑，实现**对话与画布零失步**。
5. **前端 V1 编辑与图表边界（v3 定稿 #5）**：
   - V1 单页手工编辑定位为**结构化表单微调**（页标题、讲者备注、各 Block 的文本/要点项/表格单元格/图表数据标签），保存即调用 `POST /api/ppt/{deckId}/slide/update` 并同步重渲染；复杂版式重构（如改两栏为时间线、换图表类型、大段重写）明确引导走左侧对话 `edit_ppt_slide`。
   - 4 类数据图表（`bar` / `column` / `line` / `pie`）采用**零依赖纯 SVG 轻量组件**（`PptChartSvg.vue`），支持主题色板绑定，确保在 `transform: scale()` 任意缩放比下矢量锐利清晰、零 ECharts/Chart.js 包体积膨胀。
6. **数据库建表迁移约束（v3 定稿 #6）**：
   - 延续项目既有运维约定：将含 `status` / `stage` / `error_msg` 的 `ppt_deck` 完整建表及幂等增量 SQL 写入 `docs/schema.sql`，**不引入 Flyway，不在 Java 启动期自动执行任何 DDL**（上线前手工执行一次 SQL）。
7. **v2 既有底层加固全量保留**：
   - 模型槽位全链路对齐（`AbstractHarnessModeHandler#resolveEffectiveModelSlot()` + `TurnServiceImpl` 使用 `handler.primaryModelSlot()`）；
   - `invokeStructuredModel(ModelSlotEnum.PPT, ...)` 流式聚合 + 线程安全 `UsageAccumulator` 手动累加 `ChatUsage` + `PptJsonNormalizer` 清洗；
   - 零 AWT 确定性 CJK/Latin 宽度度量 + POI 5.4.1 公开 CTXml `normAutofit`（零反射、零宿主机字体依赖）；
   - SSE 生成期仅推单页增量帧 `stage="slide_ready"`（`O(N)` 流量），终态仅推轻量摘要，`AgentEventMapper` 对 `stage="outline"` 落消息块（按 `artifactId` 去重）；
   - 4 个工具全部直接实现官方 `AgentTool` 接口；全部新增后端 Bean 注入 `ObjectMapper` 统一标注 `@Qualifier("jackson2ObjectMapper")`；写接口前置 `409 TURN_ACTIVE_CONFLICT` + `revision` 乐观锁保护。

---

## 二、完整文件结构映射（File Structure Map）

### 后端新增与修改

| 操作 | 精确文件路径 | 职责 |
|---|---|---|
| Modify | `pom.xml` | 新增 `org.apache.poi:poi-ooxml:5.4.1` 与 `org.apache.pdfbox:pdfbox:3.0.5` |
| Modify | `src/main/resources/application.yaml` | 新增 `webagent.models.slots.ppt` 与 `webagent.ppt.*` 配置 |
| Modify | `docs/schema.sql` | 新增 `ppt_deck` 表（含正交 `status`、`stage`、`error_msg`、`outline_json`、`slides_json`、`source_summary`、`revision`、`artifact_id`）及幂等增量 SQL，无 Flyway |
| Create | `src/main/resources/ppt/themes/{editorial,corporate,minimal,dark}.json` | 4 套主题 JSON（唯一数据源，后端经 `/api/ppt/themes` 下发前端） |
| Create | `src/main/resources/ppt/flex-presets/presets.json` | 12 套高频 Flex 布局预设 JSON |
| Modify | `src/main/java/com/mcc/webagent/common/enums/{AgentModeEnum,ArtifactKindEnum,ModelSlotEnum,EventSourceEnum}.java` | 启用 `PPT` 模式、新增 `ArtifactKindEnum.PPT("ppt")`（画布 SSE）并保留既有 `ArtifactKindEnum.PPT_FILE("ppt_file")`（DB 归档，与 `WEB_APP`/`SITE_DIST` 对称）、新增 `ModelSlotEnum.PPT("ppt")`、`EventSourceEnum.PPT_MAKER("ppt-maker")` |
| Create | `src/main/java/com/mcc/webagent/common/enums/{PptDeckStatusEnum,PptStageEnum,PptSlideStatusEnum}.java` | 正交状态枚举：`OUTLINE_DRAFT/RUNNING/PAUSED/READY/FAILED`、`OUTLINE/SLIDES/IMAGES/RENDER`、`PENDING/READY/FALLBACK/FAILED` |
| Create | `src/main/java/com/mcc/webagent/model/po/PptDeckPO.java` | `ppt_deck` 表实体（含 `status`、`stage`、`errorMsg`） |
| Create | `src/main/java/com/mcc/webagent/mapper/PptDeckMapper.java` | MyBatis-Plus Mapper |
| Create | `src/main/java/com/mcc/webagent/model/dto/{PptOutlineDTO,PptFlexNodeDTO,PptBlockDTO,PptSlideDTO,PptSourceSectionDTO,PptExportReportDTO,PptThemeDTO,ArtifactDownloadDTO}.java` | 强类型 PPT 领域与产物下载 DTO（`PptSlideDTO` 含 `status` 字段） |
| Create | `src/main/java/com/mcc/webagent/model/request/{UpdatePptOutlineRequest,UpdatePptSlideRequest,SwitchPptThemeRequest}.java` | 画布大纲/单页微调/换主题请求体 |
| Create | `src/main/java/com/mcc/webagent/model/vo/{PptDeckVO,ArtifactUploadVO}.java` | PPT 画布视图（含 `status`/`stage`/`errorMsg`）与文档附件上传返回视图 |
| Create | `src/main/java/com/mcc/webagent/strategy/PptImageProvider.java` & `strategy/VectorPlaceholderImageProvider.java` | V1 `IMAGES` 阶段直通矢量占位策略 + V2 AI 生图扩展点 |
| Create | `src/main/java/com/mcc/webagent/manager/{PptCatalogManager,PptJsonNormalizer,DocumentIngestManager,PptLayoutSolverManager,PptxRenderManager}.java` | 主题缓存、LLM JSON 清洗、文档解析（输出 `PptSourceSectionDTO`）、零 AWT Flex 求解与溢出检查、POI 无反射原生渲染与回读校验 |
| Create | `src/main/java/com/mcc/webagent/service/{PptService,ArtifactService}.java` & `service/impl/{PptServiceImpl,ArtifactServiceImpl}.java` | PPT 正交 DAG 编排服务（断点续做、单页 FALLBACK 降级、画布同步重渲染、轻量摘要生成）与通用产物上传/预览/下载服务 |
| Modify | `src/main/java/com/mcc/webagent/controller/ArtifactController.java` | 落地 `POST /api/artifacts/upload`（支持 `conversationId` 可选）、`GET /api/artifacts/{id}/content`、`GET /api/artifacts/{id}/download` |
| Create | `src/main/java/com/mcc/webagent/controller/PptController.java` | `GET /api/ppt/themes`、`GET /api/ppt/by-conversation/{conversationId}`、`POST /api/ppt/{deckId}/outline/update`、`POST /api/ppt/{deckId}/slide/update`、`POST /api/ppt/{deckId}/theme` |
| Modify | `src/main/java/com/mcc/webagent/agent/mode/{AgentModeHandler,AbstractHarnessModeHandler,ChatModeHandler,WebAppModeHandler,TurnExecutionContext}.java` | 泛化 `primaryModelSlot()`、`executeHarnessRun()` 模板方法与 `attachmentIds` 透传 |
| Modify | `src/main/java/com/mcc/webagent/agent/event/{AgentEventMapper,UsageAccumulator}.java` | `outline` 阶段产物块持久化（按 `artifactId` 去重）与 `UsageAccumulator` 并发线程安全 |
| Create | `src/main/java/com/mcc/webagent/agent/ppt/{TurnPptContext,PptAgentToolFactory}.java` & `agent/mode/PptModeHandler.java` | 4 个原生 `AgentTool` 实例注册 + `PptModeHandler`（每轮注入 `<current_ppt_deck_state>` 摘要） |
| Modify | `src/main/java/com/mcc/webagent/manager/TurnPersistenceManager.java` | 重启自愈同步将孤儿 `ppt_deck.status = 'RUNNING'` 收敛为 `PAUSED`/`OUTLINE_DRAFT`/`FAILED` |
| Modify | `src/main/java/com/mcc/webagent/service/impl/{ConversationServiceImpl,TurnServiceImpl}.java` | `loadLatestArtifact` 按模式泛化（含 PPT `GENERATING`/`READY`）；`forkConversation` 深拷贝 `ppt_deck` 并流式复制 `.pptx` 至新键新建 `artifact`；`submitTurn` 校验 `attachmentIds` 归属并回填 `conversation_id`；`launchTurn` 按 `handler.primaryModelSlot()` 记 `modelId` |

### 前端新增与修改

| 操作 | 精确文件路径 | 职责 |
|---|---|---|
| Create | `frontend/src/types/ppt.ts` | `PptDeckStatus`、`PptStage`、`PptSlideStatus`、`PptDeck`、`PptOutline`、`PptSlide`、`PptFlexNode`、`PptBlock`、`PptTheme`、`UploadedAttachment` 类型定义 |
| Create | `frontend/src/api/ppt.ts` | `uploadArtifactAttachment`、`listPptThemes`、`getPptByConversation`、`updatePptOutline`、`updatePptSlide`、`switchPptTheme`、`getArtifactDownloadUrl` |
| Create | `frontend/src/stores/ppt.ts` | `usePptStore`（动态缓存 `GET /api/ppt/themes`、按 `pageIndex` 合并 `slide_ready` 增量帧、处理 `PAUSED`/`FALLBACK` 状态、同步重渲染 Loading、`hydrateFromConversation`、`resetCanvas`） |
| Create | `frontend/src/utils/pptFlexSolver.ts` | 与后端 `PptLayoutSolverManager` 严格同源的 960×540pt 纯函数几何布局求解器 |
| Create | `frontend/src/components/ppt/{PptChartSvg,PptOutlineEditor,PptSlideEditDrawer,PptSlideRenderer,PptCanvas}.vue` | 零依赖纯 SVG 4 类图表（`bar`/`column`/`line`/`pie`）、HITL 大纲编辑器、V1 结构化单页微调表单抽屉、16:9 等比同源幻灯片渲染器、PPT 右侧工作台画布 |
| Create | `frontend/src/components/ArtifactCanvas.vue` | 多态右侧画布分发器（按模式渲染 `WebAppCanvas` / `PptCanvas`） |
| Modify | `frontend/src/views/WorkspaceView.vue` | 多态 `isAnyCanvasOpen` / `canShowCanvasToggle` / `toggleActiveCanvas()`、顶栏 PPT 徽章、宽化 `handleNewDraft` |
| Modify | `frontend/src/components/{VersionCard,ChatStream,Sidebar,Composer}.vue` | `VersionCard` 支持 PPT 产物卡片、`ChatStream` 补 PPT 欢迎语/点击回调、`Sidebar` 宽化 `new-draft`、`Composer` 解锁 PPT 胶囊 + `POST /api/artifacts/upload` 草稿/会话附件上传 |
| Modify | `frontend/src/stores/{conversation,turn}.ts` & `frontend/src/types/conversation.ts` | 放开 `AgentMode` 类型、`selectConversation`/`startNewDraft` 联动 `pptStore`、`turnStore` 分发 `ppt` 增量帧与 `attachmentIds` 透传 |

---

## 三、分步 TDD 实施计划（Bite-Sized Tasks）

### Task 1: 引入 POI / PDFBox 依赖、配置属性与正交枚举体系

**Files:**
- Modify: `pom.xml`
- Modify: `src/main/resources/application.yaml`
- Modify: `src/main/java/com/mcc/webagent/config/WebAgentProperties.java`
- Modify: `src/main/java/com/mcc/webagent/common/enums/{AgentModeEnum,ArtifactKindEnum,ModelSlotEnum,EventSourceEnum}.java`
- Create: `src/main/java/com/mcc/webagent/common/enums/PptDeckStatusEnum.java`
- Create: `src/main/java/com/mcc/webagent/common/enums/PptStageEnum.java`
- Create: `src/main/java/com/mcc/webagent/common/enums/PptSlideStatusEnum.java`
- Test: `src/test/java/com/mcc/webagent/common/enums/PptEnumsAndConfigTest.java`

- [ ] **Step 1: 编写失败的枚举与配置单测**

```java
package com.mcc.webagent.common.enums;

import com.mcc.webagent.config.WebAgentProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PptEnumsAndConfigTest {

    @Test
    void pptModeModelSlotAndOrthogonalEnumsAreDefined() {
        assertThat(AgentModeEnum.PPT.isMvpEnabled()).isTrue();
        assertThat(AgentModeEnum.fromCode("ppt")).contains(AgentModeEnum.PPT);
        assertThat(ModelSlotEnum.PPT.getCode()).isEqualTo("ppt");
        assertThat(ArtifactKindEnum.PPT.getCode()).isEqualTo("ppt");
        assertThat(ArtifactKindEnum.PPT_FILE.getCode()).isEqualTo("ppt_file");
        assertThat(EventSourceEnum.PPT_MAKER.getCode()).isEqualTo("ppt-maker");

        assertThat(PptDeckStatusEnum.values()).extracting(PptDeckStatusEnum::getCode)
                .containsExactly("OUTLINE_DRAFT", "RUNNING", "PAUSED", "READY", "FAILED");
        assertThat(PptStageEnum.values()).extracting(PptStageEnum::getCode)
                .containsExactly("OUTLINE", "SLIDES", "IMAGES", "RENDER");
        assertThat(PptSlideStatusEnum.values()).extracting(PptSlideStatusEnum::getCode)
                .containsExactly("PENDING", "READY", "FALLBACK", "FAILED");
    }

    @Test
    void pptPropertiesHaveSafeDefaults() {
        WebAgentProperties props = new WebAgentProperties();
        assertThat(props.getPpt().getSlideConcurrency()).isGreaterThanOrEqualTo(2);
        assertThat(props.getPpt().getMaxSlideRepairAttempts()).isEqualTo(1);
        assertThat(props.getPpt().getDefaultThemeId()).isEqualTo("editorial");
        assertThat(props.getPpt().getMaxSlides()).isEqualTo(20);
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `.\mvnw.cmd -o test -Dtest=PptEnumsAndConfigTest`
Expected: FAIL（`ModelSlotEnum.PPT`、3 个 PPT 正交枚举、`WebAgentProperties#getPpt` 尚未定义）

- [ ] **Step 3: 添加依赖、配置与枚举实现**

1. 在 `pom.xml` 新增 `org.apache.poi:poi-ooxml:5.4.1` 与 `org.apache.pdfbox:pdfbox:3.0.5`；
2. 创建 `PptDeckStatusEnum`（`OUTLINE_DRAFT`, `RUNNING`, `PAUSED`, `READY`, `FAILED`）、`PptStageEnum`（`OUTLINE`, `SLIDES`, `IMAGES`, `RENDER`）、`PptSlideStatusEnum`（`PENDING`, `READY`, `FALLBACK`, `FAILED`）；
3. 在 `AgentModeEnum` 启用 `PPT("ppt", "ppt-maker", true)`；新增 `ArtifactKindEnum.PPT("ppt")`（画布 SSE 产物类型），完整保留仓库既有的 `ArtifactKindEnum.PPT_FILE("ppt_file")`（DB `artifact.kind` 归档类型，与 `WEB_APP`/`SITE_DIST` 严格对称）；补充 `ModelSlotEnum.PPT("ppt")`、`EventSourceEnum.PPT_MAKER("ppt-maker")`；
4. 在 `WebAgentProperties` 新增 `Ppt` 配置组（`slideConcurrency=4`, `maxSlideRepairAttempts=1`, `defaultThemeId="editorial"`, `maxSlides=20`）并在 `application.yaml` 配置 `webagent.models.slots.ppt`（默认复用 `DASHSCOPE_API_KEY` / `qwen-plus`）与 `webagent.ppt`。

- [ ] **Step 4: 运行测试验证通过**

Run: `.\mvnw.cmd test -Dtest=PptEnumsAndConfigTest`
Expected: PASS (`Tests run: 2, Failures: 0`)

- [ ] **Step 5: 提交本步改动**

```bash
git add pom.xml src/main/resources/application.yaml src/main/java/com/mcc/webagent/config/WebAgentProperties.java src/main/java/com/mcc/webagent/common/enums/ src/test/java/com/mcc/webagent/common/enums/PptEnumsAndConfigTest.java
git commit -m "feat(ppt): add POI/PDFBox dependencies, PPT config properties, and orthogonal enums"
```

---

### Task 2: `ppt_deck` 表结构（手工 SQL）、PO / Mapper 与强类型模型定义

**Files:**
- Modify: `docs/schema.sql`
- Create: `src/main/java/com/mcc/webagent/model/po/PptDeckPO.java`
- Create: `src/main/java/com/mcc/webagent/mapper/PptDeckMapper.java`
- Create: `src/main/java/com/mcc/webagent/model/dto/{PptOutlineDTO,PptFlexNodeDTO,PptBlockDTO,PptSlideDTO,PptSourceSectionDTO,PptExportReportDTO,PptThemeDTO,ArtifactDownloadDTO}.java`
- Create: `src/main/java/com/mcc/webagent/model/request/{UpdatePptOutlineRequest,UpdatePptSlideRequest,SwitchPptThemeRequest}.java`
- Create: `src/main/java/com/mcc/webagent/model/vo/{PptDeckVO,ArtifactUploadVO}.java`
- Modify: `src/test/java/com/mcc/webagent/WebAgentApplicationTests.java`（新增 `@MockitoBean PptDeckMapper`）
- Test: `src/test/java/com/mcc/webagent/model/dto/PptModelSerializationTest.java`

- [ ] **Step 1: 在 `docs/schema.sql` 新增 `ppt_deck` 完整建表与幂等增量 SQL（不引入 Flyway，不在 Java 启动期跑 DDL）**

```sql
-- =============================================================================
-- PPT 生成模块：演示文稿主表（上线前手工执行一次，无 Flyway / 无启动期 DDL）
-- =============================================================================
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
```

- [ ] **Step 2: 编写强类型序列化单测（含单页 `status` 与 `PptSourceSectionDTO`）**

```java
package com.mcc.webagent.model.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PptModelSerializationTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void roundTripsSlideWithStatusFlexTreeAndBlocks() throws Exception {
        PptBlockDTO titleBlock = new PptBlockDTO();
        titleBlock.setId("b1");
        titleBlock.setType("text");
        titleBlock.setText("核心架构设计");

        PptFlexNodeDTO leaf = new PptFlexNodeDTO();
        leaf.setType("block");
        leaf.setBlockId("b1");

        PptFlexNodeDTO root = new PptFlexNodeDTO();
        root.setType("column");
        root.setGapPt(12.0);
        root.setChildren(List.of(leaf));

        PptSlideDTO slide = new PptSlideDTO();
        slide.setPageIndex(1);
        slide.setTitle("架构总览");
        slide.setStatus(PptSlideStatusEnum.READY.getCode());
        slide.setLayoutTree(root);
        slide.setBlocks(List.of(titleBlock));

        String json = mapper.writeValueAsString(slide);
        PptSlideDTO restored = mapper.readValue(json, PptSlideDTO.class);
        assertThat(restored.getTitle()).isEqualTo("架构总览");
        assertThat(restored.getStatus()).isEqualTo("READY");
        assertThat(restored.getLayoutTree().getChildren()).hasSize(1);
        assertThat(restored.getBlocks().get(0).getText()).isEqualTo("核心架构设计");
    }
}
```

- [ ] **Step 3: 运行测试确认失败**

Run: `.\mvnw.cmd -o test -Dtest=PptModelSerializationTest`
Expected: FAIL

- [ ] **Step 4: 实现 `PptDeckPO`、`PptDeckMapper` 与全部 DTO / Request / VO，并同步更新 `WebAgentApplicationTests`**

说明：
- `PptDeckPO` 包含 `status`、`stage`、`errorMsg`、`outlineJson`、`slidesJson`、`sourceSummary`、`revision`、`artifactId`，JSONB 字段均绑定 `PgJsonbTypeHandler`；
- `PptSlideDTO` 包含 `pageIndex`、`title`、`status`（默认 `PENDING`）、`speakerNotes`、`layoutTree`、`blocks`；
- `PptDeckVO` 暴露 `id`、`conversationId`、`artifactId`、`title`、`themeId`、`status`、`stage`、`errorMsg`、`revision`、`outline`、`slides`、`downloadUrl`、`updatedAt`；
- 严禁在 `service/*.java` 或 `controller/*.java` 中导入任何 `model.po.*`。

- [ ] **Step 5: 运行测试验证通过**

Run: `.\mvnw.cmd -o test -Dtest=PptModelSerializationTest,WebAgentApplicationTests`
Expected: PASS

- [ ] **Step 6: 提交本步改动**

```bash
git add docs/schema.sql src/main/java/com/mcc/webagent/model/ src/main/java/com/mcc/webagent/mapper/PptDeckMapper.java src/test/java/com/mcc/webagent/
git commit -m "feat(ppt): add ppt_deck manual SQL schema, PO, mapper, and typed PPT models"
```

---

### Task 3: 主题资产库 (`PptCatalogManager`)、JSON 容错清洗 (`PptJsonNormalizer`) 与零 AWT Flex 布局求解器 (`PptLayoutSolverManager`)

**Files:**
- Create: `src/main/resources/ppt/themes/{editorial,corporate,minimal,dark}.json`
- Create: `src/main/resources/ppt/flex-presets/presets.json`
- Create: `src/main/java/com/mcc/webagent/manager/PptCatalogManager.java`
- Create: `src/main/java/com/mcc/webagent/manager/PptJsonNormalizer.java`
- Create: `src/main/java/com/mcc/webagent/manager/PptLayoutSolverManager.java`
- Test: `src/test/java/com/mcc/webagent/manager/PptLayoutAndNormalizerTest.java`

- [ ] **Step 1: 编写布局求解、零 AWT 溢出检查、安全 FALLBACK 构造与 LLM JSON 容错清洗单测**

```java
package com.mcc.webagent.manager;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.PptSlideStatusEnum;
import com.mcc.webagent.model.dto.PptFlexNodeDTO;
import com.mcc.webagent.model.dto.PptSlideDTO;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PptLayoutAndNormalizerTest {

    private final PptLayoutSolverManager solver = new PptLayoutSolverManager();
    private final PptJsonNormalizer normalizer = new PptJsonNormalizer(new ObjectMapper());

    @Test
    void solvesTwoColumnRowInsideSafeAreaWithoutAwt() {
        PptFlexNodeDTO left = new PptFlexNodeDTO();
        left.setType("block");
        left.setBlockId("left_b");
        PptFlexNodeDTO right = new PptFlexNodeDTO();
        right.setType("block");
        right.setBlockId("right_b");

        PptFlexNodeDTO root = new PptFlexNodeDTO();
        root.setType("row");
        root.setGapPt(20.0);
        root.setRatios(List.of(1.0, 1.0));
        root.setChildren(List.of(left, right));

        Map<String, PptLayoutSolverManager.RectPt> rects = solver.solve(root);
        PptLayoutSolverManager.RectPt r1 = rects.get("left_b");
        PptLayoutSolverManager.RectPt r2 = rects.get("right_b");
        assertThat(r1.x() + r1.width() + 20.0).isCloseTo(r2.x(), org.assertj.core.data.Offset.offset(0.5));
        assertThat(r2.x() + r2.width()).isLessThanOrEqualTo(960.0);
        assertThat(r1.y() + r1.height()).isLessThanOrEqualTo(540.0);
    }

    @Test
    void normalizerStripsMarkdownFencesDowngradesUnknownBlockAndBuildsFallbackSlide() {
        String messy = """
                好的，这是生成的页面 JSON：
                ```json
                {
                  "pageIndex": 2,
                  "title": "容错测试",
                  "layoutTree": {"type": "block", "blockId": "b1"},
                  "blocks": [{"id": "b1", "type": "unknown_widget", "text": "正文内容"}]
                }
                ```
                希望满足要求！
                """;
        PptSlideDTO slide = normalizer.parseAndNormalizeSlide(messy, 2);
        assertThat(slide.getTitle()).isEqualTo("容错测试");
        assertThat(slide.getBlocks().get(0).getType()).isEqualTo("text");

        PptSlideDTO fallback = normalizer.buildFallbackSlide(3, "降级页标题", List.of("要点一", "要点二"));
        assertThat(fallback.getStatus()).isEqualTo(PptSlideStatusEnum.FALLBACK.getCode());
        assertThat(fallback.getBlocks()).isNotEmpty();
        assertThat(solver.checkOverflow(fallback)).isEmpty();
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `.\mvnw.cmd -o test -Dtest=PptLayoutAndNormalizerTest`
Expected: FAIL

- [ ] **Step 3: 实现主题/预设 JSON、`PptCatalogManager`、`PptJsonNormalizer` 与零 AWT `PptLayoutSolverManager`**

关键约束：
- `PptCatalogManager` 与 `PptJsonNormalizer` 均使用 `@Qualifier("jackson2ObjectMapper")` 注入 `com.fasterxml.jackson.databind.ObjectMapper`；
- `PptJsonNormalizer` 负责：剥离 ```` ```json ... ``` ```` 代码围栏、截取最外层平衡 `{...}`、补全缺失 `ratios`、将未知 `block.type` 降级为 `bullets`（若有 `items`）或 `text`、裁剪嵌套深度 `> 3` 的子树；同时提供 `buildFallbackSlide(pageIndex, title, keyPoints)` 构造必通过几何质检的安全 `FALLBACK` 页面；
- `PptLayoutSolverManager` 全程纯数学计算（CJK 字符按 `1.0em`、ASCII 按 `0.56em` 估算单行容字与总行数），**严禁引入 `java.awt.*` 或读取系统字体目录**，100% 兼容 `eclipse-temurin:21-jre` 容器。

- [ ] **Step 4: 运行测试验证通过**

Run: `.\mvnw.cmd -o test -Dtest=PptLayoutAndNormalizerTest`
Expected: PASS

- [ ] **Step 5: 提交本步改动**

```bash
git add src/main/resources/ppt/ src/main/java/com/mcc/webagent/manager/PptCatalogManager.java src/main/java/com/mcc/webagent/manager/PptJsonNormalizer.java src/main/java/com/mcc/webagent/manager/PptLayoutSolverManager.java src/test/java/com/mcc/webagent/manager/PptLayoutAndNormalizerTest.java
git commit -m "feat(ppt): add theme catalog, LLM JSON normalizer with fallback builder, and AWT-free Flex solver"
```

---

### Task 4: 原生 POI 渲染器 (`PptxRenderManager`)、V1 矢量占位策略 (`PptImageProvider`) 与文档摄取 (`DocumentIngestManager`)

**Files:**
- Create: `src/main/java/com/mcc/webagent/strategy/PptImageProvider.java`
- Create: `src/main/java/com/mcc/webagent/strategy/VectorPlaceholderImageProvider.java`
- Create: `src/main/java/com/mcc/webagent/manager/PptxRenderManager.java`
- Create: `src/main/java/com/mcc/webagent/manager/DocumentIngestManager.java`
- Test: `src/test/java/com/mcc/webagent/manager/PptxRenderManagerTest.java`
- Test: `src/test/java/com/mcc/webagent/manager/DocumentIngestManagerTest.java`

- [ ] **Step 1: 编写原生 PPTX 渲染回读与跨用户附件越权拦截单测**

验证：
1. `PptxRenderManager.renderAndVerify(...)` 渲染包含 `bullets`、`table`、`chart`（4 类：`bar`/`column`/`line`/`pie`）、`image`（V1 矢量占位）与 `speakerNotes` 的页面，回读 `XMLSlideShow` 断言 `960×540`、`slides.size() == 1`、原生 `XSLFTable` 与 `XSLFChart` 数量一致、`report.isPassed() == true`，且**无反射调用、无 AWT 调用**；
2. `DocumentIngestManager.ingestAttachments(userId, conversationId, List.of(artifactId))`：对本人 `upload` 产物正确解析 PDF/DOCX/MD/TXT 为带 `S1:1` 编号的 `List<PptSourceSectionDTO>`；若 `artifact.userId != userId` 或该附件已绑定其他 `conversationId` 抛出 `BusinessException`（HTTP 403）。

- [ ] **Step 2: 运行测试确认失败**

Run: `.\mvnw.cmd -o test -Dtest=PptxRenderManagerTest,DocumentIngestManagerTest`
Expected: FAIL

- [ ] **Step 3: 实现 `PptImageProvider` / `VectorPlaceholderImageProvider`、`PptxRenderManager` 与 `DocumentIngestManager`**

- `PptImageProvider`（策略接口，`resolveImageBytes(String prompt, PptThemeDTO theme)` 返回 `Optional<ImageAsset>`）：V1 默认注入 `VectorPlaceholderImageProvider`（返回 `Optional.empty()`，由 `PptxRenderManager` 绘制主题色圆角矢量占位卡片与画面说明）；`IMAGES` 阶段保留独立调用钩子，V2 无缝替换为 AI 生图与失败补偿；
- `PptxRenderManager`：全部通过 POI 5.4.1 公开 API 及公开 CTXml API（`CTTextBodyProperties#addNewNormAutofit()`）写入，严禁使用反射；
- `DocumentIngestManager`：严格校验 `artifact.getUserId().equals(userId)`、`ArtifactKindEnum.UPLOAD` 以及 `artifact.getConversationId() == null || artifact.getConversationId().equals(conversationId)`，按扩展名分派 PDFBox (`Loader.loadPDF`)、POI (`XWPFDocument`)、Markdown/TXT 解析为 `PptSourceSectionDTO` 列表。

- [ ] **Step 4: 运行测试验证通过**

Run: `.\mvnw.cmd -o test -Dtest=PptxRenderManagerTest,DocumentIngestManagerTest`
Expected: PASS

- [ ] **Step 5: 提交本步改动**

```bash
git add src/main/java/com/mcc/webagent/strategy/PptImageProvider.java src/main/java/com/mcc/webagent/strategy/VectorPlaceholderImageProvider.java src/main/java/com/mcc/webagent/manager/PptxRenderManager.java src/main/java/com/mcc/webagent/manager/DocumentIngestManager.java src/test/java/com/mcc/webagent/manager/
git commit -m "feat(ppt): add native POI renderer with readback check, V1 vector image provider, and document ingestion"
```

---

### Task 5: 泛化 `AbstractHarnessModeHandler`、`TurnExecutionContext`、`AgentEventMapper`、`TurnPersistenceManager` 与 `TurnServiceImpl`

**Files:**
- Modify: `src/main/java/com/mcc/webagent/agent/mode/AgentModeHandler.java`
- Modify: `src/main/java/com/mcc/webagent/agent/mode/AbstractHarnessModeHandler.java`
- Modify: `src/main/java/com/mcc/webagent/agent/mode/ChatModeHandler.java`
- Modify: `src/main/java/com/mcc/webagent/agent/mode/WebAppModeHandler.java`
- Modify: `src/main/java/com/mcc/webagent/agent/mode/TurnExecutionContext.java`
- Modify: `src/main/java/com/mcc/webagent/agent/event/AgentEventMapper.java`
- Modify: `src/main/java/com/mcc/webagent/agent/event/UsageAccumulator.java`
- Modify: `src/main/java/com/mcc/webagent/manager/TurnPersistenceManager.java`
- Modify: `src/main/java/com/mcc/webagent/service/impl/TurnServiceImpl.java`
- Test: `src/test/java/com/mcc/webagent/agent/event/AgentEventMapperTest.java`
- Test: `src/test/java/com/mcc/webagent/manager/TurnPersistenceManagerTest.java`

- [ ] **Step 1: 编写底座泛化与重启孤儿 Deck 自愈单测**

验证：
1. `AgentEventMapper#emitArtifactUpdate(..., GENERATING, ..., Map.of("stage", "outline", "deckId", 10L))` 会写入 `blocks`；后续同 `artifactId` 再次推 `READY` 时原地替换 `blocks` 中同一 `artifactId` 条目（不产生重复卡片）；
2. 多虚拟线程并发调用 `usageAccumulator.add(ModelSlotEnum.PPT, 100, 50)` 结果精确无竞态丢失；
3. `TurnPersistenceManager#reconcileOrphanTurns()`：启动自愈时同步把残留 `ppt_deck.status = 'RUNNING'` 的孤儿记录按进度收敛：已有已生成页 → `PAUSED`；仅大纲 → `OUTLINE_DRAFT`；空记录 → `FAILED` + `error_msg = 'PROCESS_RESTART'`；
4. `TurnServiceImpl#submitTurn`：校验 `request.getAttachmentIds()` 归属并将 `conversation_id == null` 的上传产物回填至当前 `conversationId`；跨用户或已绑定其他会话的 `attachmentId` 抛出 `403`。

- [ ] **Step 2: 实施 5 处底座泛化改造**

1. **`AgentModeHandler` & `AbstractHarnessModeHandler`**：
   - 新增 `default ModelSlotEnum primaryModelSlot() { return ModelSlotEnum.CHAT; }`；
   - `getOrCreateAgent()` 改为读取 `resolveEffectiveModelSlot()`（`modelFactory.hasSlot(primaryModelSlot()) ? primaryModelSlot() : ModelSlotEnum.CHAT`），彻底解除 `ModelSlotEnum.CHAT` 硬编码；
   - 下沉 `executeHarnessRun(TurnExecutionContext ctx, String effectiveUserInput, Consumer<RuntimeContext> contextCustomizer, Runnable extraInterruptHook, Consumer<TurnExecutionHandle> onHandleReady)` 模板方法，`ChatModeHandler` 与 `WebAppModeHandler` 直接复用。
2. **`TurnExecutionContext` & `TurnServiceImpl`**：
   - `TurnExecutionContext` 新增 `List<Long> attachmentIds`；
   - `TurnServiceImpl#submitTurn` 在提交轮次前校验 `attachmentIds` 均属 `userId` 且 `kind == upload`，并将 `conversation_id == null` 的上传行原地回填为当前 `convDTO.getId()`；
   - `TurnServiceImpl#launchTurn` 透传 `attachmentIds` 并改用 `handler.primaryModelSlot()` 解析写入 `chat_turn.model_id`。
3. **`AgentEventMapper` & `UsageAccumulator`**：
   - `emitArtifactUpdate` 当 `status.isTerminal() || "outline".equals(safeMeta.get("stage"))` 时按 `artifactId` 原地更新/追加至 `blocks`；
   - `UsageAccumulator#add` 加同步保护保证虚拟线程并发累加精确。
4. **`TurnPersistenceManager#reconcileOrphanTurns()`**：
   - 注入 `PptDeckMapper`，同步收敛残留 `ppt_deck.status = 'RUNNING'` 的孤儿 Deck（有已生成页 → `PAUSED`，仅大纲 → `OUTLINE_DRAFT`，其余 → `FAILED` 并填 `error_msg = "PROCESS_RESTART"`）。

- [ ] **Step 3: 运行全部后端回归测试**

Run: `.\mvnw.cmd -o test`
Expected: PASS

- [ ] **Step 4: 提交本步改动**

```bash
git add src/main/java/com/mcc/webagent/agent/ src/main/java/com/mcc/webagent/manager/TurnPersistenceManager.java src/main/java/com/mcc/webagent/service/impl/TurnServiceImpl.java src/test/java/com/mcc/webagent/
git commit -m "refactor(agent): generalize model slot, attachment binding, outline persistence, and orphan ppt recovery"
```

---

### Task 6: 核心业务服务 `PptService` / `PptServiceImpl`（正交 DAG 编排 + 断点续做 + 单页 FALLBACK + 画布同步重渲染 + 单稳定 Artifact）

**Files:**
- Create: `src/main/java/com/mcc/webagent/service/PptService.java`
- Create: `src/main/java/com/mcc/webagent/service/impl/PptServiceImpl.java`
- Test: `src/test/java/com/mcc/webagent/service/impl/PptServiceImplTest.java`

- [ ] **Step 1: 编写 `PptServiceImpl` 全链路单测**

覆盖 8 个核心场景：
1. **大纲生成与缓存**：`generateOutline` 首次调用解析附件并持久化 `source_summary` JSONB，创建 `ppt_deck(status=OUTLINE_DRAFT, stage=OUTLINE, revision=1)` + 单条稳定 `artifact(GENERATING)`，累加 `ModelSlotEnum.PPT` Token，推送 `stage="outline"`；
2. **Upsert 兼容编辑重答**：同一 `conversationId` 再次 `generateOutline` 执行 upsert 更新原 `ppt_deck` 并 `revision + 1`，复用同一 `artifact_id`，不抛唯一键冲突；
3. **正交 DAG 并发生成 & 增量 SSE**：`generateDeck` 直接读取 `ppt_deck.source_summary`（不重调 `DocumentIngestManager` / MinIO），推进 `SLIDES → IMAGES → RENDER`；虚拟线程并发写 `ConcurrentHashMap`，每完成 1 页只推增量帧 `{stage:"slide_ready", readyPages, totalPages, slide}`；渲染上传 `ppt/{uid}/{deckId}/v{rev}.pptx` 并**原地更新同一 `artifact` 行**置 `READY`，终态仅推轻量摘要；
4. **单页自纠与 FALLBACK 降级**：某页校验溢出触发 1 轮自纠（计入 Token）；若自纠后仍失败，降级为 `PptSlideStatusEnum.FALLBACK` 继续推进 `IMAGES → RENDER` 并成功落盘 `status = READY`；
5. **中途暂停 PAUSED 与断点续做**：生成中途触发 `stopRequested` 后保留已完成页落库，Deck 置 `status = PAUSED`；再次调用 `generateDeck` 时跳过已 `READY` 的页，仅补全 `PENDING` / `FAILED` 页并最终 `READY`；
6. **画布直改同步重渲染**：已有 `slides` 时，`updateSlide` / `switchTheme` 同步重渲染 `.pptx`、上传 `v{rev}.pptx` 并原地更新唯一 `artifact` 行；大纲态调用 `updateOutline` 或 `switchTheme` 仅改库不触发 POI 渲染；
7. **并发保护与乐观锁**：`hasActiveTurn == true` 或 `deck.status == RUNNING` 时画布写接口抛 `409 TURN_ACTIVE_CONFLICT`；`revision` 不匹配抛 `409`；
8. **Agent 轻量摘要构建**：`buildAgentDeckSummary(userId, conversationId)` 返回紧凑的 `status/stage/theme/revision` 与每页 `pageIndex/title/status` 摘要文本。

- [ ] **Step 2: 运行测试确认失败**

Run: `.\mvnw.cmd -o test -Dtest=PptServiceImplTest`
Expected: FAIL

- [ ] **Step 3: 实现 `PptService` 与 `PptServiceImpl`**

关键实现规范：
- `@RequiredArgsConstructor`，`ObjectMapper` 标注 `@Qualifier("jackson2ObjectMapper")`；
- 封装 `invokeStructuredModel(ModelSlotEnum slot, String sysPrompt, String userPrompt, AgentEventMapper eventMapper)` 订阅 `Model.stream(...)` 聚合文本并线程安全累加 `ChatUsage`；
- `generateDeck` 正交阶段拆分为独立阶段方法并在阶段边界落库检查点（便于 V2 零重构接入异步 AI 生图与失败捞起）：
  1. `executeSlidesStage(...)`：置 `status = RUNNING, stage = SLIDES, error_msg = null` 落库检查点；加载已有 `slides_json`（按 `pageIndex` 放进 `ConcurrentHashMap`），仅对 `status != READY` 的页提交虚拟线程 + `Semaphore(slideConcurrency)` 并发生成（第 2 轮直接读 `ppt_deck.source_summary`）；响应 `stopRequested` 时保留已完成页落库并置 `status = PAUSED` 返回；单页自纠 `maxSlideRepairAttempts`（默认 1）次后若仍不合格，调用 `normalizer.buildFallbackSlide(...)` 标 `FALLBACK`；阶段结束落库 `slides_json` 检查点；
  2. `executeImagesStage(...)`：置 `stage = IMAGES` 落库检查点（V1 遍历 `image` Block 经 `PptImageProvider` 矢量占位直通，V2 无缝插拔 AI 生图与失败补偿捞起）；
  3. `executeRenderStage(...)`：置 `stage = RENDER` 落库检查点；`PptxRenderManager.renderAndVerify` → 上传 `ppt/{uid}/{deckId}/v{rev}.pptx` → **原地更新唯一 `artifact(kind=ppt_file)` 行**（`object_key`, `size_bytes`, `sha256`, `status=READY`, `meta`）→ 更新 `ppt_deck(status=READY, stage=RENDER, error_msg=null, revision=rev)` → 推轻量终态摘要帧（SSE `kind="ppt"`）；
  4. 捕获整阶段不可恢复异常时记录 `status = FAILED, error_msg = safeMessage` 并更新 `artifact(status=FAILED)`。
- `updateSlide` / `switchTheme`（画布直改）：加活跃轮次 & `RUNNING` 校验 + `revision` 乐观锁；若 `!slides.isEmpty()`，同步调用 `renderUploadAndUpdateArtifact(...)` 保证下载即最新。

- [ ] **Step 4: 运行测试验证通过**

Run: `.\mvnw.cmd -o test -Dtest=PptServiceImplTest`
Expected: PASS

- [ ] **Step 5: 提交本步改动**

```bash
git add src/main/java/com/mcc/webagent/service/PptService.java src/main/java/com/mcc/webagent/service/impl/PptServiceImpl.java src/test/java/com/mcc/webagent/service/impl/PptServiceImplTest.java
git commit -m "feat(ppt): implement PptService with orthogonal DAG stages, pause/resume, fallback, and sync re-render"
```

---

### Task 7: AgentScope 2.0.5 集成（4 个原生 `AgentTool` + `PptModeHandler` 动态 Deck 摘要注入）

**Files:**
- Create: `src/main/java/com/mcc/webagent/agent/ppt/TurnPptContext.java`
- Create: `src/main/java/com/mcc/webagent/agent/ppt/PptAgentToolFactory.java`
- Create: `src/main/java/com/mcc/webagent/agent/mode/PptModeHandler.java`
- Test: `src/test/java/com/mcc/webagent/agent/ppt/PptAgentToolsTest.java`

- [ ] **Step 1: 编写 `PptModeHandler` 与 `AgentTool` 契约单测**

验证：
1. `PptModeHandler` 声明 `mode() == AgentModeEnum.PPT`、`agentId() == "ppt-maker"`、`primaryModelSlot() == ModelSlotEnum.PPT`；
2. `PptAgentToolFactory.createTools()` 返回 4 个标准 `AgentTool` 实例（`generate_ppt_outline`、`generate_ppt_deck`、`edit_ppt_slide`、`switch_ppt_theme`），其 `getParameters()` JSON Schema 合法且不包含内部 `RuntimeContext` 字段；
3. 调用 `callAsync(ToolCallParam)` 时从 `param.getRuntimeContext().get(TurnPptContext.class)` 取上下文并在 `Schedulers.boundedElastic()` 委派至 `PptService`；
4. `PptModeHandler#buildEffectiveUserPrompt(ctx)` 当会话已存在 `ppt_deck` 时，在用户输入前自动拼装 `<current_ppt_deck_state>...</current_ppt_deck_state>` 轻量摘要（含 `deckId`/`status`/`stage`/`themeId`/各页标题与状态），确保画布直改后主 Agent 立即可见。

- [ ] **Step 2: 实现 `TurnPptContext`、`PptAgentToolFactory` 与 `PptModeHandler`**

完全对齐 `BuildAndPreviewSiteTool` 模式：直接实现 `io.agentscope.core.tool.AgentTool` 接口（零 `@Tool` 注解反射），在 `PptModeHandler#customToolkit()` 中逐个 `toolkit.registerAgentTool(tool)`；`PptModeHandler#execute(...)` 先拉取 `pptService.buildAgentDeckSummary(ctx.userId(), ctx.conversationId())` 拼入当轮提示，再复用 `AbstractHarnessModeHandler#executeHarnessRun(...)`。

- [ ] **Step 3: 运行测试验证通过**

Run: `.\mvnw.cmd -o test -Dtest=PptAgentToolsTest,WebAgentApplicationTests`
Expected: PASS

- [ ] **Step 4: 提交本步改动**

```bash
git add src/main/java/com/mcc/webagent/agent/ppt/ src/main/java/com/mcc/webagent/agent/mode/PptModeHandler.java src/test/java/com/mcc/webagent/agent/ppt/
git commit -m "feat(ppt): integrate PptModeHandler with live deck summary injection and four AgentTool implementations"
```

---

### Task 8: `ArtifactController`（草稿可上传 `/upload`、`/content`、`/download`）、`PptController` 与 `ConversationServiceImpl`（PPT Fork 流式复制 `.pptx`）

**Files:**
- Create: `src/main/java/com/mcc/webagent/service/ArtifactService.java`
- Create: `src/main/java/com/mcc/webagent/service/impl/ArtifactServiceImpl.java`
- Modify: `src/main/java/com/mcc/webagent/controller/ArtifactController.java`
- Create: `src/main/java/com/mcc/webagent/controller/PptController.java`
- Modify: `src/main/java/com/mcc/webagent/service/impl/ConversationServiceImpl.java`
- Test: `src/test/java/com/mcc/webagent/service/impl/ArtifactServiceImplTest.java`
- Test: `src/test/java/com/mcc/webagent/service/impl/ConversationServiceImplTest.java`

- [ ] **Step 1: 编写 `ArtifactServiceImplTest` 与 `ConversationServiceImplTest` 扩展用例**

覆盖：
1. `POST /api/artifacts/upload` 支持 `conversationId` 为 `null`（草稿态上传）或归属本人的会话 ID，复用 `FileStorageService.upload("ATTACHMENT", file)` 落 `artifact(kind=upload, userId=uid, status=READY)` 返回 `ArtifactUploadVO`；
2. `GET /api/artifacts/{id}/content` & `/download` 本人校验通过，跨用户抛 403；
3. `ConversationServiceImpl#loadLatestArtifact` 对 `mode=ppt` 查 `PPT_FILE` 且允许 `GENERATING`/`READY`（大纲态/暂停态刷新不丢）；
4. `ConversationServiceImpl#forkConversation`：跨模式后缀支持 `"（PPT）"`；同模式 `ppt -> ppt` Fork 时深拷贝 `ppt_deck`（含 `outline_json`、`slides_json`、`source_summary`、`theme_id`、`status`、`stage`、`error_msg`），若源已 `READY` 则通过现有 `ObjectStorageManager#getObject` + `putObject` 流式复制到 `ppt/{uid}/{newDeckId}/v1.pptx` 并新建 `artifact` 行，验证不触发 `unique (bucket, object_key)` 冲突且零 `ObjectStorageManager` 接口变更。

- [ ] **Step 2: 实现 `ArtifactServiceImpl`、`ArtifactController`、`PptController` 与 `ConversationServiceImpl` 泛化**

全部 REST 接口严格遵循 `GET` / `POST` 约定、JSON 接口直接返回 `Result<T>`（仅二进制下载流返回 `ResponseEntity<Resource>`）：
- `POST /api/artifacts/upload`（`MultipartFile file`, `@RequestParam(required = false) Long conversationId`）→ `Result<ArtifactUploadVO>`
- `GET /api/artifacts/{id}/content` → `Result<Object>`（PPT 返回 `PptDeckVO`）
- `GET /api/artifacts/{id}/download` → `ResponseEntity<Resource>`（`X-Content-Type-Options: nosniff` + `ContentDisposition.attachment()`）
- `GET /api/ppt/themes` → `Result<List<PptThemeDTO>>`
- `GET /api/ppt/by-conversation/{conversationId}` → `Result<PptDeckVO>`
- `POST /api/ppt/{deckId}/outline/update` → `Result<PptDeckVO>`
- `POST /api/ppt/{deckId}/slide/update` → `Result<PptDeckVO>`（有 `slides` 时同步重渲染 `.pptx` 并原地更新 `artifact`）
- `POST /api/ppt/{deckId}/theme` → `Result<PptDeckVO>`（有 `slides` 时同步重渲染 `.pptx` 并原地更新 `artifact`）

- [ ] **Step 3: 运行全量后端测试与静态规范检查**

Run: `.\mvnw.cmd -o test`
Expected: PASS（0 `model.po.*` 泄漏至 Service/Controller、0 `PUT`/`DELETE`、全部单测全绿）

- [ ] **Step 4: 提交本步改动**

```bash
git add src/main/java/com/mcc/webagent/service/ArtifactService.java src/main/java/com/mcc/webagent/service/impl/ArtifactServiceImpl.java src/main/java/com/mcc/webagent/controller/ArtifactController.java src/main/java/com/mcc/webagent/controller/PptController.java src/main/java/com/mcc/webagent/service/impl/ConversationServiceImpl.java src/test/java/com/mcc/webagent/service/impl/
git commit -m "feat(ppt): add draft-compatible artifact upload, PptController, and stream-copied PPT fork"
```

---

### Task 9: 前端同源布局求解器、零依赖纯 SVG 图表、`usePptStore`、结构化微调表单与多态画布 (`PptCanvas` + `ArtifactCanvas`)

**Files:**
- Create: `frontend/src/types/ppt.ts`
- Create: `frontend/src/api/ppt.ts`
- Create: `frontend/src/stores/ppt.ts`
- Create: `frontend/src/utils/pptFlexSolver.ts`
- Create: `frontend/src/components/ppt/PptChartSvg.vue`
- Create: `frontend/src/components/ppt/PptOutlineEditor.vue`
- Create: `frontend/src/components/ppt/PptSlideEditDrawer.vue`
- Create: `frontend/src/components/ppt/PptSlideRenderer.vue`
- Create: `frontend/src/components/ppt/PptCanvas.vue`
- Create: `frontend/src/components/ArtifactCanvas.vue`
- Test: `frontend/tests/pptFlexSolver.spec.ts`
- Test: `frontend/tests/pptStore.spec.ts`

- [ ] **Step 1: 编写 `pptFlexSolver`、`PptChartSvg` 与 `pptStore` 单测**

验证：
1. `solveFlexLayout` 与后端 `PptLayoutSolverManager` 产出的 960×540pt 坐标一致；
2. `pptStore.onArtifactUpdate` 正确处理 `stage="outline"`、`stage="slide_ready"`（按 `pageIndex` 原地合并单页增量，不丢已有页）、`status="PAUSED"`（展示「继续生成剩余页」操作）与 `stage="ready"`（更新 `downloadUrl` 与终态状态）；
3. `pptStore.ensureThemesLoaded()` 拉取并缓存 `GET /api/ppt/themes`（前端零重复 Theme JSON 文件）。

- [ ] **Step 2: 实现前端 PPT 渲染、结构化微调与多态画布组件**

关键设计边界：
- **`PptChartSvg.vue`**：零外部图表依赖，纯 SVG 实现 `bar`（水平条形）、`column`（垂直柱状）、`line`（折线+数据点）、`pie`（环形/饼图+图例）4 类图表，配色严格绑定当前 `PptTheme` 色板，在 960×540 `transform: scale()` 下保持矢量清晰；
- **`PptSlideEditDrawer.vue`**：V1 结构化表单微调（页标题、讲者备注、各 Block 的 `text` / `items` 要点增删改 / `headers` & `rows` 表格微调），保存时显示「正在同步重渲染 `.pptx`…」状态并调用 `POST /api/ppt/{deckId}/slide/update`；底部提示「需要大幅改版或调整版式，请直接在左侧对话描述」；
- **`PptSlideRenderer.vue`**：基于 `pptFlexSolver.ts` 按 960×540 等比渲染每页，并为每个 Block 外层容器顺手挂载 `data-wa-block-id` 与 `data-wa-page-index` 属性（零额外复杂度，供模块二直接打通 PPT 画布块级点选）；
- **`PptCanvas.vue`**：
  - 大纲态（`OUTLINE_DRAFT`）展示 `PptOutlineEditor`（支持拖拽/上下移排序、增删页、编辑标题要点、选择主题、点击「确认大纲并生成」触发对话）；
  - 运行/暂停/就绪态展示左侧缩略图轨（标记每页 `READY` / `FALLBACK` / `PENDING` / `FAILED` 徽章）+ 中央 16:9 等比主舞台 + 顶部工具栏（阶段徽章、主题切换、单页结构化编辑、暂停态「继续生成」、一键下载 `.pptx`）。

- [ ] **Step 3: 运行前端单测与类型检查**

Run: `cd frontend && pnpm run typecheck && pnpm vitest run tests/pptFlexSolver.spec.ts tests/pptStore.spec.ts`
Expected: PASS

- [ ] **Step 4: 提交本步改动**

```bash
git add frontend/src/types/ppt.ts frontend/src/api/ppt.ts frontend/src/stores/ppt.ts frontend/src/utils/pptFlexSolver.ts frontend/src/components/ppt/ frontend/src/components/ArtifactCanvas.vue frontend/tests/ppt*.spec.ts
git commit -m "feat(frontend): add isomorphic PPT flex solver, pure SVG charts, structured slide editor, and ArtifactCanvas"
```

---

### Task 10: 全量解除前端 `web_app`/`siteStore` 硬编码、解锁 PPT 胶囊与草稿附件上传并全栈回归

**Files:**
- Modify: `frontend/src/views/WorkspaceView.vue`
- Modify: `frontend/src/components/VersionCard.vue`
- Modify: `frontend/src/components/ChatStream.vue`
- Modify: `frontend/src/components/Sidebar.vue`
- Modify: `frontend/src/components/Composer.vue`
- Modify: `frontend/src/stores/conversation.ts`
- Modify: `frontend/src/stores/turn.ts`
- Modify: `frontend/src/types/conversation.ts`
- Test: `frontend/tests/components.spec.ts`
- Test: `frontend/tests/workspaceLayout.spec.ts`
- Test: `frontend/tests/conversationStore.spec.ts`

- [ ] **Step 1: 解除全部 4 处前端硬编码并接通完整交互闭环**

1. **`WorkspaceView.vue`**：
   - 将 `siteStore.isCanvasOpen` 替换为多态 `isAnyCanvasOpen`（`siteStore.isCanvasOpen || pptStore.isCanvasOpen`）；
   - `canShowCanvasToggle` 与 `toggleActiveCanvas()` 按当前 `mode` 分发至 `siteStore` 或 `pptStore`；
   - 顶栏补充「PPT 生成」徽章；右侧 `<WebAppCanvas>` 替换为 `<ArtifactCanvas v-if="isAnyCanvasOpen" />`；
   - `handleNewDraft` 宽化为 `'chat' | 'web_app' | 'ppt'`。
2. **`VersionCard.vue` & `ChatStream.vue`**：
   - `VersionCard.vue` 按 `block.kind === 'ppt'` 切换 `Presentation` 图标与专属文案（大纲待确认 / 生成进度 / 已暂停 / PPT 演示文稿），在 `stage === 'outline'` 时允许点击直接展开右侧大纲编辑器；
   - `ChatStream.vue#handlePreviewArtifact` 按 `block.kind === 'ppt'` 派发至 `pptStore.openCanvasForArtifact(block)`；补充 `ppt` 模式欢迎语与 3 条 `starterPrompts`。
3. **`Sidebar.vue` & `Composer.vue`**：
   - `Sidebar.vue` 宽化 `new-draft` emit 类型至 `'chat' | 'web_app' | 'ppt'`；
   - `Composer.vue` 解除 `mode-capsule-ppt` 的 `disabled`，在 PPT 模式（草稿态或会话态均可）提供「上传参考文档（PDF/DOCX/MD/TXT）」按钮与已上传附件 Chips，调用 `POST /api/artifacts/upload`（草稿态 `conversationId` 留空，提交轮次时后端自动校验归属并回填 `conversation_id`），并在发送时传入 `attachmentIds`。
4. **`stores/conversation.ts` & `stores/turn.ts`**：
   - `selectConversation` 在 `mode === 'ppt'` 时调用 `usePptStore().hydrateFromConversation(...)`；`startNewDraft` / `catch` / `resetState` 同步 `usePptStore().resetCanvas()`；
   - `turnStore#submitTurn` 支持可选 `attachmentIds`；`handleFrame('artifact_update')` 对 `data.kind === 'ppt'` 分发全部状态至 `usePptStore().onArtifactUpdate(data)`。

- [ ] **Step 2: 补充前端单测并运行前后端全量验证**

Run:
```powershell
.\mvnw.cmd -o test
Push-Location frontend
pnpm run typecheck && pnpm test && pnpm run build
Pop-Location
```
Expected: 后端全量单测 PASS；前端 `vue-tsc` 0 错误、Vitest 全部用例 PASS、`vite build` 零错误。

- [ ] **Step 3: 提交最终联调改动**

```bash
git add frontend/src/ frontend/tests/
git commit -m "feat(ppt): decouple polymorphic canvas, unlock PPT composer & draft attachment upload, and complete E2E integration"
```

---

## 四、演进与定稿对照表（v1 → v2 → v3）

| 阶段 | 关键决策 / 审查项 | 最终定稿落地方式 |
|---|---|---|
| **v2 (P0/P1/P2)** | 附件归属断链、大纲刷新丢失、模型槽位写死与漏记 Token、零字体容器崩溃、SSE `O(N²)` 膨胀、并发丢页、`AgentTool` 无反射、前端硬编码 | 全部 8 项加固完整保留于 v3 骨架 |
| **v3 #1** | 归档模型 & Fork 唯一键冲突 | 单 Deck 单条稳定 `artifact` 行，重渲染上传 `v{rev}.pptx` 后原地更新；同模式 `ppt -> ppt` Fork 深拷贝 `ppt_deck`，若源 `READY` 则用现有 `ObjectStorageManager.getObject + putObject` 流式复制到 `ppt/{uid}/{newDeckId}/v1.pptx` 并新建 `artifact` 行 |
| **v3 #2** | DAG 阶段编排 & 断点容错 | `ppt_deck` 正交 `status`（`OUTLINE_DRAFT`/`RUNNING`/`PAUSED`/`READY`/`FAILED`）+ `stage`（`OUTLINE`→`SLIDES`→`IMAGES`→`RENDER`）+ `error_msg`；单页 `status`（`PENDING`/`READY`/`FALLBACK`/`FAILED`）；V1 `IMAGES` 矢量直通；中途停止落 `PAUSED` 支持断点续做；单页自纠仍失败降级 `FALLBACK`；启动自愈同步收敛孤儿 `RUNNING` Deck |
| **v3 #3** | 参考文档跨轮挂载与缓存 | `POST /api/artifacts/upload` 允许先落 `conversation_id = null`；`submitTurn` 校验归属并回填 `conversation_id`；解析出的 `SourceSection[]` 持久化至 `ppt_deck.source_summary` JSONB 供第 2 轮直接读库复用 |
| **v3 #4** | 画布直改渲染时机 & Agent 同步 | 已有 `slides` 时，画布改页/换主题同步重渲染 `.pptx` 并原地更新 `artifact`（大纲态仅改库）；`PptModeHandler` 每轮前注入最新 `ppt_deck` 轻量摘要，保证对话与画布零失步 |
| **v3 #5** | 前端 V1 编辑与图表边界 | V1 单页手工编辑采用结构化表单微调（标题/备注/文本/要点/表格），复杂改版走 `edit_ppt_slide`；4 类图表（`bar`/`column`/`line`/`pie`）采用零依赖纯 SVG 组件 |
| **v3 #6** | 数据库建表迁移 | `docs/schema.sql` 维护完整建表与幂等增量 SQL，不引入 Flyway，不在 Java 启动期跑 DDL（上线前手工执行一次） |
